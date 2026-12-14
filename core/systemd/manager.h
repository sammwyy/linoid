#pragma once

#include "abi.h"

#include <chrono>
#include <map>
#include <string>
#include <vector>

using Clock = std::chrono::steady_clock;
using std::string;

struct Unit {
    string name, description, path, directory, restart = "no", error;
    std::vector<string> args;
    std::map<string, string> environment;
    int delay = 1;
    bool notify = false;
};

struct Service {
    Unit unit;
    pid_t pid = 0;
    int output = -1, status = 0;
    string partial;
    bool stopping = false, ready = false, restart = false;
    unsigned attempts = 0, job = 0;
    Clock::time_point started{}, deadline{};
    string active() const;
    string sub() const;
    string load() const;
    bool enabled() const;
    void log(const string &message, int priority = 6) const;
    void drain();
    void start();
    void stop(bool again);
    void tick();
    void complete(const char *result);
};

extern std::map<string, Service> services;
extern string units;
extern bool quitting;
bool unit_name(const string &name);
void reload();
void dispatch(sd_bus *bus, sd_bus_message *message);
void job_removed(unsigned id, const string &name, const char *result);
void close_journal();
