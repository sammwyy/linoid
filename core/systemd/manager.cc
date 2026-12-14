#include "manager.h"

#include <csignal>
#include <cstring>
#include <fcntl.h>
#include <poll.h>
#include <stdexcept>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

using namespace std::chrono_literals;
std::map<string, Service> services;
bool quitting;
static volatile sig_atomic_t stopping;
static std::vector<sd_bus *> clients;
static string notify_path;

string Service::load() const { return unit.path.empty() ? "not-found" : unit.error.empty() ? "loaded" : "bad-setting"; }
string Service::active() const {
    if (stopping) return "deactivating";
    if (restart || (pid && !ready)) return "activating";
    return pid ? "active" : status ? "failed" : "inactive";
}
string Service::sub() const {
    if (stopping) return "stop-sigterm";
    if (restart) return "auto-restart";
    return pid ? ready ? "running" : "start" : status ? "failed" : "dead";
}

void Service::complete(const char *result) {
    if (job) job_removed(job, unit.name, result);
    job = 0;
}

void Service::drain() {
    char data[4096];
    if (output < 0) return;
    // Bound work per turn so a noisy service cannot starve Stop or other clients.
    for (int batch = 0; batch < 4; ++batch) {
        ssize_t count = read(output, data, sizeof(data));
        if (count <= 0) break;
        for (ssize_t i = 0; i < count; i++) {
            if (data[i] != '\n') partial += data[i];
            if (data[i] == '\n' || partial.size() >= 8192) {
                log(partial);
                partial.clear();
            }
        }
    }
}

void Service::start() {
    restart = false;
    if (pid) return complete("done");
    ready = false;
    status = 1;
    if (quitting || load() != "loaded" || ++attempts > 5) {
        log("Unable to start: " + (attempts > 5 ? "restart limit reached" : unit.error), 3);
        return complete("failed");
    }
    int pipefd[2];
    if (pipe2(pipefd, O_CLOEXEC)) return complete("failed");
    pid_t parent = getpid();
    pid = fork();
    if (!pid) {
        if (setpgid(0, 0) || prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != parent) _exit(125);
        if (dup2(pipefd[1], 1) < 0 || dup2(pipefd[1], 2) < 0) _exit(125);
        signal(SIGPIPE, SIG_DFL);
        signal(SIGTERM, SIG_DFL);
        for (auto &[key, value] : unit.environment) {
            if (setenv(key.c_str(), value.c_str(), 1)) _exit(125);
        }
        if (unit.notify) setenv("NOTIFY_SOCKET", notify_path.c_str(), 1);
        if (chdir(unit.directory.empty() ? getenv("HOME") : unit.directory.c_str())) {
            perror("WorkingDirectory");
            _exit(200);
        }
        std::vector<char *> args;
        for (auto &s : unit.args) args.push_back(s.data());
        args.push_back(nullptr);
        execvp(args[0], args.data());
        perror("ExecStart");
        _exit(203);
    }
    close(pipefd[1]);
    if (pid < 0) {
        pid = 0;
        close(pipefd[0]);
        return complete("failed");
    }
    setpgid(pid, pid);
    output = pipefd[0];
    fcntl(output, F_SETFL, O_NONBLOCK);
    started = Clock::now();
    deadline = started + (unit.notify ? 10s : 60ms);
    status = 0;
    log("Starting " + unit.name);
}

void Service::stop(bool again) {
    restart = again;
    if (!pid) {
        status = 0;
        if (again) start();
        else complete("done");
        return;
    }
    stopping = true;
    deadline = Clock::now() + (quitting ? 250ms : 2s);
    kill(-pid, SIGTERM);
}

void Service::tick() {
    auto now = Clock::now();
    if (!pid) {
        if (restart && now >= deadline && !quitting) start();
        return;
    }
    drain();
    siginfo_t info{};
    if (waitid(P_PID, pid, &info, WEXITED | WNOHANG | WNOWAIT) == 0 && info.si_pid == pid) {
        // Reap only after cleaning the group: the leader PID is still pinned.
        kill(-pid, SIGKILL);
        int code;
        if (waitpid(pid, &code, 0) != pid) return;
        drain();
        if (!partial.empty()) log(partial);
        partial.clear();
        close(output);
        output = -1;
        status = stopping ? 0 : WIFEXITED(code) ? WEXITSTATUS(code) : 128 + WTERMSIG(code);
        if (!stopping && unit.notify && !ready && !status) status = 1;
        log("Exited with status " + std::to_string(status), status ? 3 : 6);
        pid = 0;
        if (stopping) {
            stopping = false;
            if (restart && !quitting) return start();
        } else if (!quitting && (unit.restart == "always" || (status && unit.restart == "on-failure"))) {
            if (now - started > 30s) attempts = 0;
            restart = true;
            deadline = now + std::chrono::seconds(unit.delay);
        }
        complete(status ? "failed" : "done");
    } else if (now >= deadline) {
        if (stopping) kill(-pid, SIGKILL);
        else if (!ready && unit.notify) {
            log("Timed out waiting for READY=1", 3);
            kill(-pid, SIGKILL);
        } else if (!ready) {
            ready = true;
            complete("done");
        }
    }
}

static int endpoint(const string &path, int type) {
    sockaddr_un addr{};
    addr.sun_family = AF_UNIX;
    if (path.size() >= sizeof(addr.sun_path)) throw std::runtime_error("Runtime path too long");
    strcpy(addr.sun_path, path.c_str());
    int fd = socket(AF_UNIX, type | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    int yes = 1;
    if (fd < 0 || bind(fd, (sockaddr *)&addr, sizeof(addr)) ||
        (type == SOCK_STREAM ? listen(fd, 16) : setsockopt(fd, SOL_SOCKET, SO_PASSCRED, &yes, sizeof(yes))))
        throw std::runtime_error(strerror(errno));
    return fd;
}

static void notify(int fd) {
    char data[4096];
    alignas(cmsghdr) char control[CMSG_SPACE(sizeof(ucred))];
    iovec buffer{data, sizeof(data)};
    msghdr msg{};
    msg.msg_iov = &buffer;
    msg.msg_iovlen = 1;
    msg.msg_control = control;
    msg.msg_controllen = sizeof(control);
    ssize_t n = recvmsg(fd, &msg, 0);
    if (n <= 0 || msg.msg_flags & (MSG_TRUNC | MSG_CTRUNC)) return;
    auto *c = CMSG_FIRSTHDR(&msg);
    if (!c || c->cmsg_level != SOL_SOCKET || c->cmsg_type != SCM_CREDENTIALS) return;
    auto *cred = (ucred *)CMSG_DATA(c);
    if (cred->uid != getuid() || ("\n" + string(data, n) + "\n").find("\nREADY=1\n") == string::npos) return;
    for (auto &[name, service] : services) {
        if (service.pid == cred->pid && service.unit.notify && !service.stopping && !service.ready) {
            service.ready = true;
            service.log("Ready");
            service.complete("done");
        }
    }
}

static void accept_client(int server) {
    int fd = accept4(server, nullptr, nullptr, SOCK_NONBLOCK | SOCK_CLOEXEC);
    if (fd < 0) return;
    ucred credentials{};
    socklen_t len = sizeof(credentials);
    sd_id128_t id{};
    sd_bus *bus = nullptr;
    if (clients.size() >= 32 || getsockopt(fd, SOL_SOCKET, SO_PEERCRED, &credentials, &len)
        || credentials.uid != getuid() || sd_id128_randomize(&id) < 0 || sd_bus_new(&bus) < 0
        || sd_bus_set_fd(bus, fd, fd) < 0) {
        close(fd);
        sd_bus_close_unref(bus);
        return;
    }
    if (sd_bus_set_server(bus, 1, id) < 0 || sd_bus_start(bus) < 0) sd_bus_close_unref(bus);
    else clients.push_back(bus);
}

void job_removed(unsigned id, const string &name, const char *result) {
    string path = "/org/freedesktop/systemd1/job/" + std::to_string(id);
    for (auto *bus : clients)
        sd_bus_emit_signal(bus, "/org/freedesktop/systemd1", "org.freedesktop.systemd1.Manager",
                           "JobRemoved", "uoss", id, path.c_str(), name.c_str(), result);
}

static void serve() {
    string runtime = string(getenv("XDG_RUNTIME_DIR")) + "/systemd/";
    units = string(getenv("HOME")) + "/.config/systemd/user";
    notify_path = runtime + "notify";
    int server = endpoint(runtime + "private", SOCK_STREAM);
    int notifications = endpoint(notify_path, SOCK_DGRAM);
    reload();
    for (auto &[name, unit] : services) if (unit.enabled()) unit.start();
    for (;;) {
        if (stopping && !quitting) {
            quitting = true;
            for (auto &[name, unit] : services) unit.stop(false);
        }
        bool live = false;
        std::vector<pollfd> fds = {{server, POLLIN, 0}, {notifications, POLLIN, 0}};
        for (auto &[name, unit] : services) {
            unit.tick();
            if (unit.pid) {
                live = true;
                fds.push_back({unit.output, POLLIN, 0});
            }
        }
        if (quitting && !live) break;
        for (auto it = clients.begin(); it != clients.end();) {
            sd_bus *bus = *it;
            int r;
            for (int count = 0; count < 16; ++count) {
                sd_bus_message *msg = nullptr;
                r = sd_bus_process(bus, &msg);
                if (r <= 0) break;
                if (msg) {
                    uint8_t type;
                    if (sd_bus_message_get_type(msg, &type) >= 0 && type == 1) dispatch(bus, msg);
                    sd_bus_message_unref(msg);
                }
            }
            if (r < 0 || sd_bus_get_events(bus) < 0) {
                sd_bus_close_unref(bus);
                it = clients.erase(it);
            } else {
                fds.push_back({sd_bus_get_fd(bus), (short)sd_bus_get_events(bus), 0});
                ++it;
            }
        }
        if (poll(fds.data(), fds.size(), live ? 80 : 250) > 0) {
            if (!quitting && fds[0].revents) accept_client(server);
            if (fds[1].revents) notify(notifications);
        }
    }
    close_journal();
}

int main() {
    if (!getenv("XDG_RUNTIME_DIR") || !getenv("LINOID_JOURNAL") || !getenv("HOME")) return 125;
    umask(0077);
    signal(SIGTERM, [](int) { stopping = 1; });
    signal(SIGPIPE, SIG_IGN);
    try { serve(); }
    catch (const std::exception &error) {
        fprintf(stderr, "User manager unavailable: %s\n", error.what());
        return 1;
    }
    return 0;
}
