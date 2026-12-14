#include "manager.h"

#include <algorithm>
#include <cstring>
#include <dirent.h>
#include <fcntl.h>
#include <sstream>
#include <stdexcept>
#include <sys/stat.h>
#include <unistd.h>

string units;

bool unit_name(const string &name) {
    return name.size() > 8 && name.size() <= 128 && name.compare(name.size() - 8, 8, ".service") == 0
        && std::isalnum((unsigned char)name[0]) && name.find_first_not_of(
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_.@-") == string::npos;
}

static string trim(const string &s) {
    size_t start = s.find_first_not_of(" \t\r");
    return start == string::npos ? "" : s.substr(start, s.find_last_not_of(" \t\r") - start + 1);
}

// A strict subset of systemd.syntax, not shell evaluation.
static std::vector<string> words(const string &s) {
    std::vector<string> result;
    string word;
    char quote = 0;
    bool started = false;
    for (size_t i = 0; i < s.size(); ++i) {
        char ch = s[i];
        if (!quote && (ch == ' ' || ch == '\t')) {
            if (started) result.push_back(word);
            word.clear();
            started = false;
            continue;
        }
        started = true;
        if (ch == '\\') {
            if (++i == s.size() || !strchr("\"'\\", s[i])) throw std::runtime_error("Unsupported escape");
            word += s[i];
        } else if (ch == quote) quote = 0;
        else if (!quote && (ch == '\'' || ch == '"')) quote = ch;
        else if (ch == '$' || ch == '%') throw std::runtime_error("Unsupported expansion");
        else word += ch;
    }
    if (quote) throw std::runtime_error("Unclosed quote");
    if (started) result.push_back(word);
    return result;
}

static void parse(Unit &u, const string &data) {
    std::istringstream input(data);
    string section, line;
    while (std::getline(input, line)) {
        line = trim(line);
        if (line.empty() || line[0] == '#' || line[0] == ';') continue;
        if (line[0] == '[' && line.back() == ']') {
            section = line;
            continue;
        }
        auto eq = line.find('=');
        if (eq == string::npos) throw std::runtime_error("Expected key=value");
        string key = trim(line.substr(0, eq)), value = trim(line.substr(eq + 1));
        if (section == "[Unit]" && key == "Description") u.description = value;
        else if (section == "[Install]" && key == "WantedBy" && value == "default.target") continue;
        else if (section != "[Service]") throw std::runtime_error("Unsupported " + section + " " + key);
        else if (key == "ExecStart") {
            if (!u.args.empty()) throw std::runtime_error("Multiple ExecStart lines");
            u.args = words(value);
        } else if (key == "Environment") {
            for (const auto &pair : words(value)) {
                auto separator = pair.find('=');
                if (!separator || separator == string::npos) throw std::runtime_error("Invalid Environment");
                u.environment[pair.substr(0, separator)] = pair.substr(separator + 1);
            }
        } else if (key == "WorkingDirectory" && !value.empty() && value[0] == '/' && value.find('%') == string::npos)
            u.directory = value;
        else if (key == "Type" && (value == "simple" || value == "notify")) u.notify = value == "notify";
        else if (key == "Restart" && (value == "no" || value == "on-failure" || value == "always")) u.restart = value;
        else if (key == "RestartSec") {
            if (!value.empty() && value.back() == 's') value.pop_back();
            if (value.empty() || value.size() > 4 || value.find_first_not_of("0123456789") != string::npos)
                throw std::runtime_error("Expected RestartSec in seconds");
            u.delay = std::max(1, std::stoi(value));
        } else throw std::runtime_error("Unsupported directive: " + key);
    }
    if (u.args.empty() || u.args.front().empty() || (u.args.front()[0] != '/' &&
        u.args.front().find('/') != string::npos)) throw std::runtime_error("Expected ExecStart executable");
}

bool Service::enabled() const {
    string path = units + "/default.target.wants/" + unit.name;
    char target[4096];
    ssize_t n = readlink(path.c_str(), target, sizeof(target));
    return n > 0 && (string(target, n) == unit.path || string(target, n) == "../" + unit.name);
}

void reload() {
    DIR *dir = opendir(units.c_str());
    if (!dir) throw std::runtime_error("Cannot open user unit directory");
    for (auto &[name, service] : services) service.unit.path.clear();
    while (auto *entry = readdir(dir)) {
        string name = entry->d_name;
        if (!unit_name(name) || (!services.count(name) && services.size() >= 128)) continue;
        Unit u;
        u.name = u.description = name;
        u.path = units + "/" + name;
        int fd = openat(dirfd(dir), name.c_str(), O_RDONLY | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK);
        struct stat st{};
        char data[16385];
        ssize_t count = fd >= 0 && fstat(fd, &st) == 0 && S_ISREG(st.st_mode) ? read(fd, data, sizeof(data)) : -1;
        if (fd >= 0) close(fd);
        if (count < 0 || count != st.st_size || count >= (ssize_t)sizeof(data) || memchr(data, 0, count))
            u.error = "Expected a regular unit file up to 16 KiB";
        else {
            try { parse(u, string(data, count)); }
            catch (const std::runtime_error &error) { u.error = error.what(); }
        }
        services[name].unit = std::move(u);
    }
    closedir(dir);
    for (auto it = services.begin(); it != services.end();) {
        if (it->second.unit.path.empty() && !it->second.pid && !it->second.job) it = services.erase(it);
        else ++it;
    }
}
