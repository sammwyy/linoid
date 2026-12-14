#pragma once

#include <cstdint>
#include <sys/types.h>
#include <sys/uio.h>

// Only the symbols used from the version-pinned Fedora systemd-shared DSO.
// The journal writer is private ABI. Never resolve it from a host library.
extern "C" {
struct sd_bus;
struct sd_bus_message;
union sd_id128_t { uint8_t bytes[16]; uint64_t words[2]; };
int sd_id128_randomize(sd_id128_t *);
int sd_bus_new(sd_bus **);
int sd_bus_set_fd(sd_bus *, int, int);
int sd_bus_set_server(sd_bus *, int, sd_id128_t);
int sd_bus_start(sd_bus *);
int sd_bus_get_fd(sd_bus *);
int sd_bus_get_events(sd_bus *);
int sd_bus_process(sd_bus *, sd_bus_message **);
sd_bus *sd_bus_close_unref(sd_bus *);
int sd_bus_message_get_type(sd_bus_message *, uint8_t *);
const char *sd_bus_message_get_member(sd_bus_message *);
const char *sd_bus_message_get_path(sd_bus_message *);
const char *sd_bus_message_get_interface(sd_bus_message *);
int sd_bus_message_read(sd_bus_message *, const char *, ...);
int sd_bus_message_enter_container(sd_bus_message *, char, const char *);
int sd_bus_message_exit_container(sd_bus_message *);
int sd_bus_message_new_method_return(sd_bus_message *, sd_bus_message **);
int sd_bus_message_open_container(sd_bus_message *, char, const char *);
int sd_bus_message_close_container(sd_bus_message *);
int sd_bus_message_append(sd_bus_message *, const char *, ...);
int sd_bus_send(sd_bus *, sd_bus_message *, uint64_t *);
sd_bus_message *sd_bus_message_unref(sd_bus_message *);
int sd_bus_reply_method_return(sd_bus_message *, const char *, ...);
int sd_bus_reply_method_errorf(sd_bus_message *, const char *, const char *, ...);
int sd_bus_emit_signal(sd_bus *, const char *, const char *, const char *, const char *, ...);
int sd_bus_path_encode(const char *, const char *, char **);
int sd_bus_path_decode(const char *, const char *, char **);

struct JournalFile;
struct MMapCache;
MMapCache *mmap_cache_new();
MMapCache *mmap_cache_unref(MMapCache *);
int journal_file_open(int, const char *, int, int, mode_t, uint64_t, void *, MMapCache *, JournalFile *, JournalFile **);
int journal_file_append_entry(JournalFile *, const void *, const sd_id128_t *, const iovec *, size_t,
                              uint64_t *, sd_id128_t *, void **, uint64_t *);
JournalFile *journal_file_offline_close(JournalFile *);
}
