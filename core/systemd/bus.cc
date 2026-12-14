#include "manager.h"

#include <cstdlib>
#include <cstring>
#include <fnmatch.h>
#include <stdexcept>
#include <variant>

static constexpr auto manager = "/org/freedesktop/systemd1";
static constexpr auto unit_path = "/org/freedesktop/systemd1/unit";
static unsigned next_job;
using Property = std::variant<string, unsigned, int, bool>;
using Properties = std::map<string, Property>;

static string object(const string &name) {
    char *encoded = nullptr;
    if (sd_bus_path_encode(unit_path, name.c_str(), &encoded) < 0) throw std::runtime_error("Invalid unit name");
    string result(encoded);
    free(encoded);
    return result;
}

static string decode(const char *path) {
    char *decoded = nullptr;
    if (sd_bus_path_decode(path, unit_path, &decoded) <= 0) return {};
    string result(decoded);
    free(decoded);
    return result;
}

static Properties properties(const char *path) {
    if (!strcmp(path, manager)) {
        unsigned failed = 0;
        for (auto &[name, unit] : services) if (unit.active() == "failed") ++failed;
        return {{"Version", string("Linoid user manager 1")}, {"SystemState", string(failed ? "degraded" : "running")},
                {"NFailedUnits", failed}, {"NUnits", (unsigned)services.size()}};
    }
    string id = decode(path);
    if (!services.count(id))
        return {{"Id", id}, {"LoadState", string("not-found")}, {"ActiveState", string("inactive")}, {"SubState", string("dead")}};
    auto &s = services.at(id);
    return {{"Id", id}, {"Description", s.unit.description}, {"FragmentPath", s.unit.path},
        {"LoadState", s.load()}, {"ActiveState", s.active()}, {"SubState", s.sub()},
        {"MainPID", (unsigned)s.pid}, {"ExecMainPID", (unsigned)s.pid}, {"ExecMainStatus", s.status},
        {"NeedDaemonReload", false}, {"UnitFileState", string(s.enabled() ? "enabled" : "disabled")},
        {"Result", string(s.status ? "exit-code" : "success")}, {"StatusText", s.unit.error}};
}

static void append(sd_bus_message *m, const Property &p) {
    if (auto value = std::get_if<string>(&p)) sd_bus_message_append(m, "v", "s", value->c_str());
    else if (auto value = std::get_if<unsigned>(&p)) sd_bus_message_append(m, "v", "u", *value);
    else if (auto value = std::get_if<int>(&p)) sd_bus_message_append(m, "v", "i", *value);
    else sd_bus_message_append(m, "v", "b", (int)std::get<bool>(p));
}

struct Reply {
    sd_bus_message *message = nullptr;
    explicit Reply(sd_bus_message *call) {
        if (sd_bus_message_new_method_return(call, &message) < 0) throw std::runtime_error("Cannot construct reply");
    }
    ~Reply() { sd_bus_message_unref(message); }
};

static std::vector<string> array(sd_bus_message *call) {
    std::vector<string> values;
    if (sd_bus_message_enter_container(call, 'a', "s") <= 0) throw std::runtime_error("Expected array");
    const char *value;
    while (sd_bus_message_read(call, "s", &value) > 0) {
        if (values.size() >= 128) throw std::runtime_error("Too many filters");
        values.emplace_back(value);
    }
    if (sd_bus_message_exit_container(call) < 0) throw std::runtime_error("Malformed array");
    return values;
}

static bool matches(const std::vector<string> &patterns, const string &value) {
    for (auto &pattern : patterns) if (!fnmatch(pattern.c_str(), value.c_str(), 0)) return true;
    return patterns.empty();
}

static int method(sd_bus *bus, sd_bus_message *call) {
    const char *path = sd_bus_message_get_path(call);
    string member = sd_bus_message_get_member(call);
    string interface = sd_bus_message_get_interface(call) ?: "";
    if (interface == "org.freedesktop.DBus.Properties" && (member == "GetAll" || member == "Get")) {
        const char *iface, *key = nullptr;
        auto values = properties(path);
        Reply reply(call);
        if (member == "Get") {
            if (sd_bus_message_read(call, "ss", &iface, &key) <= 0 || !values.count(key)) {
                if (key && !strcmp(key, "TriggeredBy") && services.count(decode(path)))
                    return sd_bus_reply_method_return(call, "v", "as", 0u);
                return sd_bus_reply_method_errorf(call, "org.freedesktop.DBus.Error.UnknownProperty", "Unknown property");
            }
            append(reply.message, values.at(key));
        } else {
            sd_bus_message_open_container(reply.message, 'a', "{sv}");
            for (auto &[name, value] : values) {
                sd_bus_message_open_container(reply.message, 'e', "sv");
                sd_bus_message_append(reply.message, "s", name.c_str());
                append(reply.message, value);
                sd_bus_message_close_container(reply.message);
            }
            sd_bus_message_close_container(reply.message);
        }
        return sd_bus_send(bus, reply.message, nullptr);
    }
    if (quitting || strcmp(path, manager) || interface != "org.freedesktop.systemd1.Manager") return -1;
    if (member == "Reload") {
        reload();
        return sd_bus_reply_method_return(call, "");
    }
    if (member == "ListUnits" || member == "ListUnitsByPatterns" || member == "ListUnitsFiltered") {
        std::vector<string> states, names;
        if (member != "ListUnits") states = array(call);
        if (member == "ListUnitsByPatterns") names = array(call);
        Reply reply(call);
        sd_bus_message_open_container(reply.message, 'a', "(ssssssouso)");
        for (auto &[id, s] : services) {
            if (!matches(names, id) || !(matches(states, s.active()) || matches(states, s.sub()) || matches(states, s.load()))) continue;
            sd_bus_message_append(reply.message, "(ssssssouso)", id.c_str(), s.unit.description.c_str(),
                    s.load().c_str(), s.active().c_str(), s.sub().c_str(), "", object(id).c_str(),
                    0u, "", "/");
        }
        sd_bus_message_close_container(reply.message);
        return sd_bus_send(bus, reply.message, nullptr);
    }
    const char *name;
    if (sd_bus_message_read(call, "s", &name) <= 0) return -1;
    if (!services.count(name)) return sd_bus_reply_method_errorf(call, "org.freedesktop.systemd1.NoSuchUnit",
                                                                 "User unit %s not found", name);
    auto &s = services.at(name);
    if (member == "GetUnit" || member == "LoadUnit")
        return sd_bus_reply_method_return(call, "o", object(name).c_str());
    if (member == "GetUnitFileState") return sd_bus_reply_method_return(call, "s", s.enabled() ? "enabled" : "disabled");
    if (member == "ResetFailedUnit") {
        s.attempts = 0;
        if (!s.pid) s.status = 0;
        return sd_bus_reply_method_return(call, "");
    }
    if (member != "StartUnit" && member != "StopUnit" && member != "RestartUnit") return -1;
    const char *mode;
    if (sd_bus_message_read(call, "s", &mode) <= 0 || (strcmp(mode, "replace") && strcmp(mode, "fail"))) return -1;
    if (member != "StopUnit" && s.load() != "loaded") throw std::runtime_error(s.unit.error);
    if (s.job && member != "StopUnit") throw std::runtime_error("Unit has a pending job");
    if (s.job) s.complete("canceled");
    s.job = ++next_job;
    string job = string(manager) + "/job/" + std::to_string(s.job);
    int result = sd_bus_reply_method_return(call, "o", job.c_str());
    s.attempts = 0;
    if (member == "StartUnit") s.start();
    else s.stop(member == "RestartUnit");
    return result;
}

void dispatch(sd_bus *bus, sd_bus_message *message) {
    try {
        if (method(bus, message) < 0)
            sd_bus_reply_method_errorf(message, "org.freedesktop.DBus.Error.UnknownMethod",
                    "Unsupported Linoid operation: %s", sd_bus_message_get_member(message));
    } catch (const std::exception &error) {
        sd_bus_reply_method_errorf(message, "org.freedesktop.DBus.Error.Failed", "%s", error.what());
    }
}
