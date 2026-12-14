#include <android/looper.h>
#include <android/input.h>
#include <android/native_window_jni.h>
#include <android/sharedmem.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/memfd.h>
#include <stdbool.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>
#include <wayland-server.h>
#include "keymap.h"
#include "xdg-shell-server-protocol.h"
#include "xdg-decoration-server-protocol.h"

// All protocol objects and Android window references live on one Looper.
struct rect { int x, y, w, h; };
struct positioner {
    struct rect anchor_rect;
    int width, height, dx, dy;
    unsigned anchor, gravity, adjust;
};

struct surface {
    struct wl_list link, frames, waiting, children, sibling;
    struct wl_resource *resource, *xdg, *top, *pending, *sub, *decoration;
    struct wl_resource *popup;
    struct positioner position;
    bool grabbed, dismissed;
    int64_t input_id;
    struct surface *parent;
    int x, y, next_x, next_y;
    bool sync, below, cached;
    uint32_t *next_pixels;
    int next_w, next_h;
    struct wl_listener removed;
    ANativeWindow *window;
    uint32_t *pixels;
    int w, h, requested_w, requested_h, scale;
    struct rect geometry, next_geometry;
    bool suspended, fullscreen, decoration_dirty;
    unsigned scroll_axes;
    bool configured, mapped, attached;
    int64_t id;
    char title[128];
};

static struct wl_display *display;
static struct wl_list surfaces, pointers, keyboards, touches;
static struct surface *focused;
static JNIEnv *env;
static jobject service;
static jmethodID changed, minimize;
static int64_t next_id;
static size_t allocated;
static int loop_fd;
static int screen_width, screen_height;

static uint32_t now(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint32_t)(ts.tv_sec * 1000LL + ts.tv_nsec / 1000000);
}

static void notify(struct surface *s, bool mapped) {
    s->mapped = mapped;
    jbyteArray bytes = (*env)->NewByteArray(env, strlen(s->title));
    if (!bytes) return;
    (*env)->SetByteArrayRegion(env, bytes, 0, strlen(s->title), (jbyte *)s->title);
    (*env)->CallVoidMethod(env, service, changed, (jlong)s->id, bytes, (jboolean)mapped);
    (*env)->DeleteLocalRef(env, bytes);
}

static void configure(struct surface *s) {
    if (!s->top || !s->xdg) return;
    int version = wl_resource_get_version(s->top);
    if (!s->configured && version >= XDG_TOPLEVEL_WM_CAPABILITIES_SINCE_VERSION) {
        uint32_t values[] = {XDG_TOPLEVEL_WM_CAPABILITIES_FULLSCREEN, XDG_TOPLEVEL_WM_CAPABILITIES_MINIMIZE};
        struct wl_array caps = {sizeof(values), sizeof(values), values};
        xdg_toplevel_send_wm_capabilities(s->top, &caps);
    }
    if (s->decoration && s->decoration_dirty) {
        zxdg_toplevel_decoration_v1_send_configure(s->decoration, ZXDG_TOPLEVEL_DECORATION_V1_MODE_SERVER_SIDE);
        s->decoration_dirty = false;
    }
    uint32_t flags[3];
    size_t n = 0;
    flags[n++] = s->fullscreen ? XDG_TOPLEVEL_STATE_FULLSCREEN : XDG_TOPLEVEL_STATE_MAXIMIZED;
    if (s == focused) flags[n++] = XDG_TOPLEVEL_STATE_ACTIVATED;
    if (s->suspended && version >= XDG_TOPLEVEL_STATE_SUSPENDED_SINCE_VERSION)
        flags[n++] = XDG_TOPLEVEL_STATE_SUSPENDED;
    struct wl_array states = {n * sizeof(*flags), sizeof(flags), flags};
    xdg_toplevel_send_configure(s->top, s->requested_w ?: screen_width, s->requested_h ?: screen_height, &states);
    xdg_surface_send_configure(s->xdg, wl_display_next_serial(display));
    s->configured = true;
}

static void enter(struct wl_resource *keyboard, struct surface *s) {
    struct wl_array keys = {0};
    uint32_t serial = wl_display_next_serial(display);
    wl_keyboard_send_enter(keyboard, serial, s->resource, &keys);
    wl_keyboard_send_modifiers(keyboard, serial, 0, 0, 0, 0);
}

static void focus(struct surface *s) {
    if (s == focused) return;
    struct surface *old = focused;
    focused = s;
    struct wl_resource *keyboard;
    wl_resource_for_each(keyboard, &keyboards) {
        struct wl_client *client = wl_resource_get_client(keyboard);
        if (old && client == wl_resource_get_client(old->resource))
            wl_keyboard_send_leave(keyboard, wl_display_next_serial(display), old->resource);
        if (s && client == wl_resource_get_client(s->resource)) enter(keyboard, s);
    }
    if (old && old->mapped) configure(old);
    if (s) configure(s);
}

static void send_keymap(struct wl_resource *keyboard) {
    // Qt maps the keymap privately. Legacy ashmem can return an empty
    // private mapping even though the shared mapping (used by GTK) works.
    int (*create_fd)(const char *, unsigned) = dlsym(RTLD_DEFAULT, "memfd_create");
    if (create_fd) {
        int mem = create_fd("xkb", MFD_CLOEXEC | MFD_ALLOW_SEALING);
        if (mem >= 0) {
            bool ready = write(mem, layout, sizeof(layout)) == sizeof(layout) &&
                    fcntl(mem, F_ADD_SEALS, F_SEAL_WRITE | F_SEAL_GROW | F_SEAL_SHRINK | F_SEAL_SEAL) == 0;
            if (ready) wl_keyboard_send_keymap(keyboard, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, mem, sizeof(layout));
            close(mem);
            if (ready) goto sent;
        }
    }
    int fd = ASharedMemory_create("xkb", sizeof(layout));
    if (fd < 0) { wl_resource_post_no_memory(keyboard); return; }
    void *map = mmap(NULL, sizeof(layout), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) {
        close(fd);
        wl_resource_post_no_memory(keyboard);
        return;
    }
    memcpy(map, layout, sizeof(layout));
    munmap(map, sizeof(layout));
    ASharedMemory_setProt(fd, PROT_READ);
    wl_keyboard_send_keymap(keyboard, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, fd, sizeof(layout));
    close(fd);
sent:
    if (wl_resource_get_version(keyboard) >= 4) wl_keyboard_send_repeat_info(keyboard, 25, 450);
    if (focused && wl_resource_get_client(keyboard) == wl_resource_get_client(focused->resource))
        enter(keyboard, focused);
}

static struct surface *root_surface(struct surface *s) {
    while (s->parent) s = s->parent;
    return s;
}

static bool synchronized_child(struct surface *s) {
    for (; s->parent; s = s->parent) if (s->sync) return true;
    return false;
}

static void destroy_positioner(struct wl_resource *r) {
    free(wl_resource_get_user_data(r));
}

// Anchor and gravity share the same nine compass directions in xdg-shell.
static int place_axis(int origin, int extent, int size, int offset, int anchor, int gravity,
                      unsigned adjust, int min, int max) {
    int64_t start = (int64_t)origin + offset;
    int64_t pos = start + (int64_t)extent * (1 + anchor) / 2 - (int64_t)size * (1 - gravity) / 2;
    if ((pos < min || pos + size > max) && (adjust & XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_FLIP_X)) {
        int64_t flipped = start + (int64_t)extent * (1 - anchor) / 2 - (int64_t)size * (1 + gravity) / 2;
        if (flipped >= min && flipped + size <= max) pos = flipped;
    }
    if (pos + size > max) pos = max - size;
    return pos < min ? min : (int)pos;
}

static struct rect viewport(struct surface *s);

static void configure_popup(struct surface *s) {
    static const int horizontal[] = {0, 0, 0, -1, 1, -1, -1, 1, 1};
    static const int vertical[] = {0, -1, 1, 0, 0, -1, 1, -1, 1};
    struct positioner p = s->position;
    if (!s->parent || !s->xdg || s->dismissed) return;
    if (p.width <= 0 || p.height <= 0 || p.anchor > 8 || p.gravity > 8) {
        wl_resource_post_error(s->xdg, XDG_SURFACE_ERROR_INVALID_SIZE, "Invalid popup geometry");
        return;
    }
    struct surface *root = root_surface(s);
    struct rect bounds = viewport(root);
    int width = bounds.w / root->scale, height = bounds.h / root->scale;
    if (!width || !height) {
        s->dismissed = true;
        xdg_popup_send_popup_done(s->popup);
        return;
    }
    int left = 0, top = 0;
    for (struct surface *parent = s->parent; parent != root; parent = parent->parent) {
        left -= parent->x;
        top -= parent->y;
    }
    if (p.width > width) p.width = width;
    if (p.height > height) p.height = height;
    s->x = place_axis(p.anchor_rect.x, p.anchor_rect.w, p.width, p.dx, horizontal[p.anchor],
                      horizontal[p.gravity], p.adjust, left, left + width);
    s->y = place_axis(p.anchor_rect.y, p.anchor_rect.h, p.height, p.dy, vertical[p.anchor],
                      vertical[p.gravity], p.adjust >> 1, top, top + height);
    xdg_popup_send_configure(s->popup, s->x, s->y, p.width, p.height);
    xdg_surface_send_configure(s->xdg, wl_display_next_serial(display));
    s->configured = true;
}

// wl_shm ARGB is premultiplied. Composite in stacking order into the
// Android buffer, keeping the parent image intact between child commits.
static void paint(struct surface *s, ANativeWindow_Buffer *dst, int64_t x, int64_t y) {
    if (!s->pixels) return;
    struct surface *child;
    wl_list_for_each(child, &s->children, sibling)
        if (child->below) paint(child, dst, x + child->x, y + child->y);
    if (x < dst->width && y < dst->height && x + s->w > 0 && y + s->h > 0) {
        int from = x < 0 ? -x : 0;
        int to = x + s->w > dst->width ? dst->width - x : s->w;
        for (int row = y < 0 ? -y : 0; row < s->h && row + y < dst->height; ++row) {
            uint32_t *out = (uint32_t *)dst->bits + (row + y) * dst->stride + (x + from);
            uint32_t *src = s->pixels + row * s->w + from;
            if (!s->parent && wl_list_empty(&s->children)) {
                memcpy(out, src, (to - from) * sizeof(*src));
                continue;
            }
            for (int col = from; col < to; ++col, ++src, ++out) {
                unsigned inv = 255 - (*src >> 24);
                if (!inv) *out = *src;
                else if (inv != 255) {
                    uint32_t bg = *out;
                    uint32_t rb = (((bg & 0xff00ff) * inv) >> 8) & 0xff00ff;
                    uint32_t g = (((bg & 0xff00) * inv) >> 8) & 0xff00;
                    *out = 0xff000000 | (*src + rb + g);
                }
            }
        }
    }
    wl_list_for_each(child, &s->children, sibling)
        if (!child->below && !child->popup) paint(child, dst, x + child->x, y + child->y);
    // Popup positions are relative to the parent's visible geometry, not
    // the buffer origin. Stack them above even late-created subsurfaces.
    wl_list_for_each(child, &s->children, sibling) {
        if (!child->popup || child->dismissed) continue;
        struct rect parent = viewport(s), menu = viewport(child);
        paint(child, dst, x + parent.x + (int64_t)child->x * s->scale - menu.x,
              y + parent.y + (int64_t)child->y * s->scale - menu.y);
    }
}

// Exclude client shadows and use the same transform for pointer input.
static struct rect viewport(struct surface *s) {
    struct rect g = s->geometry;
    int64_t left = (int64_t)g.x * s->scale, top = (int64_t)g.y * s->scale;
    int64_t right = left + (int64_t)g.w * s->scale, bottom = top + (int64_t)g.h * s->scale;
    if (left < 0) left = 0;
    if (top < 0) top = 0;
    if (right > s->w) right = s->w;
    if (bottom > s->h) bottom = s->h;
    if (right <= left || bottom <= top) return (struct rect){0, 0, s->w, s->h};
    return (struct rect){left, top, right - left, bottom - top};
}

static void draw(struct surface *s) {
    s = root_surface(s);
    if (s->suspended || !s->window || !s->pixels) return;
    struct rect v = viewport(s);
    if (ANativeWindow_setBuffersGeometry(s->window, v.w, v.h, WINDOW_FORMAT_RGBA_8888)) return;
    ANativeWindow_Buffer dst;
    if (ANativeWindow_lock(s->window, &dst, NULL)) return;
    if (dst.width == v.w && dst.height == v.h && dst.format == WINDOW_FORMAT_RGBA_8888) {
        if (!wl_list_empty(&s->children))
            memset(dst.bits, 0, (size_t)dst.stride * dst.height * 4);
        paint(s, &dst, -v.x, -v.y);
    }
    ANativeWindow_unlockAndPost(s->window);
}

static void forget(struct surface *s) {
    if (focused == s) focused = NULL;
    allocated -= (size_t)s->w * s->h * 4;
    free(s->pixels);
    allocated -= (size_t)s->next_w * s->next_h * 4;
    free(s->next_pixels);
    s->next_pixels = NULL;
    s->next_w = s->next_h = 0;
    s->cached = false;
    s->pixels = NULL;
    s->w = s->h = 0;
    s->suspended = false;
    s->scroll_axes = 0;
    s->input_id = 0;
    if (s->mapped) notify(s, false);
}

static void apply_children(struct surface *s, bool inherited) {
    struct surface *child;
    wl_list_for_each(child, &s->children, sibling) {
        if (child->popup) continue;
        child->x = child->next_x;
        child->y = child->next_y;
        if (!inherited && !child->sync) continue;
        if (child->cached) {
            allocated -= (size_t)child->w * child->h * 4;
            free(child->pixels);
            child->pixels = child->next_pixels;
            child->w = child->next_w;
            child->h = child->next_h;
            child->next_pixels = NULL;
            child->next_w = child->next_h = 0;
            child->cached = false;
        }
        apply_children(child, true);
    }
}

static void finish_frames(struct surface *s) {
    struct wl_resource *cb, *next;
    wl_resource_for_each_safe(cb, next, &s->waiting) {
        wl_callback_send_done(cb, now());
        wl_resource_destroy(cb);
    }
    struct surface *child;
    wl_list_for_each(child, &s->children, sibling) finish_frames(child);
}

static void commit(struct surface *s) {
    if (s->top && !s->configured) configure(s);
    if (s->popup && !s->configured) configure_popup(s);
    s->geometry = s->next_geometry;
    bool defer = synchronized_child(s);
    if (s->attached && !s->pending) {
        if (!defer) forget(s);
        else {
            allocated -= (size_t)s->next_w * s->next_h * 4;
            free(s->next_pixels);
            s->next_pixels = NULL;
            s->next_w = s->next_h = 0;
            s->cached = true;
        }
    }
    s->attached = false;
    if (s->pending) {
        struct wl_resource *resource = s->pending;
        wl_list_remove(&s->removed.link);
        s->pending = NULL;
        struct wl_shm_buffer *buffer = wl_shm_buffer_get(resource);
        if (!buffer) {
            wl_resource_post_error(s->resource, WL_SURFACE_ERROR_INVALID_SIZE, "Expected wl_shm");
            return;
        }
        int w = wl_shm_buffer_get_width(buffer), h = wl_shm_buffer_get_height(buffer);
        int stride = wl_shm_buffer_get_stride(buffer);
        size_t bytes = (size_t)w * h * 4;
        size_t previous = (defer ? (size_t)s->next_w * s->next_h : (size_t)s->w * s->h) * 4;
        if (w < 1 || h < 1 || w > 4096 || h > 4096 || stride < w * 4 ||
                allocated - previous + bytes > 96 * 1024 * 1024) {
            wl_resource_post_error(s->resource, WL_SURFACE_ERROR_INVALID_SIZE, "Invalid or oversized frame");
            return;
        }
        if (s->top || s->parent) {
            uint32_t *pixels = realloc(defer ? s->next_pixels : s->pixels, bytes);
            if (!pixels) { wl_resource_post_no_memory(s->resource); return; }
            allocated = allocated - previous + bytes;
            if (defer) {
                s->cached = true;
                s->next_pixels = pixels;
                s->next_w = w;
                s->next_h = h;
            } else {
                s->pixels = pixels;
                s->w = w;
                s->h = h;
            }
            uint32_t opaque = wl_shm_buffer_get_format(buffer) == WL_SHM_FORMAT_XRGB8888 ? 0xff000000 : 0;
            wl_shm_buffer_begin_access(buffer);
            const uint8_t *data = wl_shm_buffer_get_data(buffer);
            for (int y = 0; y < h; y++) {
                const uint8_t *row = data + (size_t)y * stride;
                for (int x = 0; x < w; x++) {
                    uint32_t p;
                    memcpy(&p, row + x * 4, 4);
                    pixels[y * w + x] = opaque | (p & 0xff00ff00) | ((p & 255) << 16) | ((p >> 16) & 255);
                }
            }
            wl_shm_buffer_end_access(buffer);
            if (s->top && !s->mapped) notify(s, true);
        }
        wl_buffer_send_release(resource);
    }
    if (!defer && (s->top || s->parent)) {
        apply_children(s, false);
        draw(s);
    }
    wl_list_insert_list(s->waiting.prev, &s->frames);
    wl_list_init(&s->frames);
    if (!root_surface(s)->suspended) finish_frames(s);
}

static void pending_destroyed(struct wl_listener *listener, void *data) {
    struct surface *s = wl_container_of(listener, s, removed);
    wl_list_remove(&listener->link);
    s->pending = NULL;
    s->attached = false;
}

static void unlink_resource(struct wl_resource *r) {
    wl_list_remove(wl_resource_get_link(r));
}

static void role_destroyed(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    if (r == s->sub || r == s->popup) {
        struct surface *parent = s->parent;
        if (parent) wl_list_remove(&s->sibling);
        s->sub = NULL;
        s->popup = NULL;
        s->grabbed = s->dismissed = s->configured = false;
        s->parent = NULL;
        forget(s);
        if (parent) draw(parent);
    }
    if (r == s->xdg) s->xdg = NULL;
    if (r == s->decoration) s->decoration = NULL;
    if (r == s->top) {
        if (s->decoration) wl_resource_set_user_data(s->decoration, NULL);
        s->decoration = NULL;
        s->top = NULL;
        s->fullscreen = false;
        s->next_geometry = (struct rect){0};
        forget(s);
        s->configured = false;
    }
}

static void surface_destroyed(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s->pending) wl_list_remove(&s->removed.link);
    if (s->top) wl_resource_set_user_data(s->top, NULL);
    if (s->xdg) wl_resource_set_user_data(s->xdg, NULL);
    if (s->decoration) wl_resource_set_user_data(s->decoration, NULL);
    if (s->sub || s->popup) {
        struct wl_resource *role = s->sub ?: s->popup;
        role_destroyed(role);
        wl_resource_set_user_data(role, NULL);
    }
    struct surface *child, *after;
    wl_list_for_each_safe(child, after, &s->children, sibling) {
        wl_list_remove(&child->sibling);
        child->parent = NULL;
    }
    struct wl_resource *cb, *next;
    wl_resource_for_each_safe(cb, next, &s->frames) wl_resource_destroy(cb);
    wl_resource_for_each_safe(cb, next, &s->waiting) wl_resource_destroy(cb);
    if (s->window) ANativeWindow_release(s->window);
    forget(s);
    wl_list_remove(&s->link);
    free(s);
}

typedef struct wl_resource Resource;
typedef union wl_argument Arg;
static Resource *create(struct wl_client *, const struct wl_interface *, int, uint32_t, void *, wl_resource_destroy_func_t);

static int requests(const void *implementation, void *target, uint32_t op, const struct wl_message *message, Arg *a) {
    Resource *r = target;
    const struct wl_interface *iface = implementation;
    struct wl_client *client = wl_resource_get_client(r);
    struct surface *s = wl_resource_get_user_data(r);
    if (!strcmp(message->name, "destroy") || !strcmp(message->name, "release")) {
        wl_resource_destroy(r);
    } else if (iface == &wl_compositor_interface && op == 0) {
        if (wl_list_length(&surfaces) >= 128 || !(s = calloc(1, sizeof(*s)))) {
            wl_client_post_no_memory(client);
            return 0;
        }
        s->resource = create(client, &wl_surface_interface, wl_resource_get_version(r), a[0].n, s, surface_destroyed);
        if (!s->resource) { free(s); return 0; }
        s->id = ++next_id;
        s->scale = 1;
        s->removed.notify = pending_destroyed;
        wl_list_init(&s->frames);
        wl_list_init(&s->waiting);
        wl_list_init(&s->children);
        wl_list_insert(&surfaces, &s->link);
    } else if (iface == &wl_compositor_interface) {
        create(client, &wl_region_interface, 1, a[0].n, NULL, NULL);
    } else if (iface == &wl_subcompositor_interface) {
        s = wl_resource_get_user_data((Resource *)a[1].o);
        struct surface *parent = wl_resource_get_user_data((Resource *)a[2].o);
        if (s->sub || s->xdg || root_surface(parent) == s) {
            wl_resource_post_error(r, WL_SUBCOMPOSITOR_ERROR_BAD_SURFACE, "Invalid subsurface");
            return 0;
        }
        s->sub = create(client, &wl_subsurface_interface, 1, a[0].n, s, role_destroyed);
        if (!s->sub) return 0;
        s->parent = parent;
        s->sync = true;
        s->below = false;
        wl_list_insert(parent->children.prev, &s->sibling);
    } else if (iface == &wl_subsurface_interface && s && s->parent) {
        if (!strcmp(message->name, "set_position")) {
            s->next_x = a[0].i;
            s->next_y = a[1].i;
        } else if (!strcmp(message->name, "set_sync")) s->sync = true;
        else if (!strcmp(message->name, "set_desync")) {
            bool flush = s->sync && !synchronized_child(s->parent);
            if (flush) { apply_children(s->parent, false); draw(s); }
            s->sync = false;
        } else {
            bool above = !strcmp(message->name, "place_above");
            struct surface *other = wl_resource_get_user_data((Resource *)a[0].o);
            if (other == s || (other != s->parent && other->parent != s->parent)) {
                wl_resource_post_error(r, WL_SUBSURFACE_ERROR_BAD_SURFACE, "Invalid sibling");
                return 0;
            }
            wl_list_remove(&s->sibling);
            if (other == s->parent) {
                s->below = !above;
                wl_list_insert(above ? &other->children : other->children.prev, &s->sibling);
            } else {
                s->below = other->below;
                wl_list_insert(above ? &other->sibling : other->sibling.prev, &s->sibling);
            }
        }
    } else if (iface == &wl_surface_interface) {
        if (!strcmp(message->name, "attach")) {
            if (s->pending) wl_list_remove(&s->removed.link);
            s->pending = (Resource *)a[0].o;
            s->attached = true;
            if (s->pending) wl_resource_add_destroy_listener(s->pending, &s->removed);
        } else if (!strcmp(message->name, "frame")) {
            Resource *cb = create(client, &wl_callback_interface, 1, a[0].n, NULL, unlink_resource);
            if (cb) wl_list_insert(s->frames.prev, wl_resource_get_link(cb));
        } else if (!strcmp(message->name, "commit")) commit(s);
        else if (!strcmp(message->name, "set_buffer_scale") && a[0].i > 0) s->scale = a[0].i;
    } else if (iface == &xdg_wm_base_interface && !strcmp(message->name, "get_xdg_surface")) {
        s = wl_resource_get_user_data((Resource *)a[1].o);
        if (s->xdg || s->sub || s->popup || s->top) wl_resource_post_error(r, XDG_WM_BASE_ERROR_ROLE, "Duplicate role");
        else s->xdg = create(client, &xdg_surface_interface, wl_resource_get_version(r), a[0].n, s, role_destroyed);
    } else if (iface == &xdg_wm_base_interface && !strcmp(message->name, "create_positioner")) {
        struct positioner *p = calloc(1, sizeof(*p));
        if (!p) wl_client_post_no_memory(client);
        else if (!create(client, &xdg_positioner_interface, wl_resource_get_version(r), a[0].n,
                         p, destroy_positioner)) free(p);
    } else if (iface == &xdg_positioner_interface) {
        struct positioner *p = wl_resource_get_user_data(r);
        if (!strcmp(message->name, "set_size")) {
            p->width = a[0].i;
            p->height = a[1].i;
        } else if (!strcmp(message->name, "set_anchor_rect")) {
            p->anchor_rect = (struct rect){a[0].i, a[1].i, a[2].i, a[3].i};
        } else if (!strcmp(message->name, "set_offset")) {
            p->dx = a[0].i;
            p->dy = a[1].i;
        } else if (!strcmp(message->name, "set_anchor")) p->anchor = a[0].u;
        else if (!strcmp(message->name, "set_gravity")) p->gravity = a[0].u;
        else if (!strcmp(message->name, "set_constraint_adjustment")) p->adjust = a[0].u;
    } else if (iface == &xdg_surface_interface && s && !strcmp(message->name, "set_window_geometry")) {
        if (a[2].i <= 0 || a[3].i <= 0)
            wl_resource_post_error(r, XDG_SURFACE_ERROR_INVALID_SIZE, "Invalid window geometry");
        else s->next_geometry = (struct rect){a[0].i, a[1].i, a[2].i, a[3].i};
    } else if (iface == &xdg_surface_interface && !strcmp(message->name, "get_toplevel")) {
        if (!s || s->top || s->popup || s->sub) wl_resource_post_error(r, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, "Invalid role");
        else s->top = create(client, &xdg_toplevel_interface, wl_resource_get_version(r), a[0].n, s, role_destroyed);
    } else if (iface == &xdg_surface_interface && !strcmp(message->name, "get_popup")) {
        struct surface *parent = a[1].o ? wl_resource_get_user_data((Resource *)a[1].o) : NULL;
        if (!s || s->top || s->popup || s->sub || !parent || !root_surface(parent)->top || root_surface(parent) == s) {
            wl_resource_post_error(r, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, "Invalid popup role or parent");
            return 0;
        }
        s->popup = create(client, &xdg_popup_interface, wl_resource_get_version(r), a[0].n, s, role_destroyed);
        if (!s->popup) return 0;
        s->position = *(struct positioner *)wl_resource_get_user_data((Resource *)a[2].o);
        s->parent = parent;
        s->sync = s->below = false;
        wl_list_insert(parent->children.prev, &s->sibling);
    } else if (iface == &xdg_popup_interface && s) {
        if (!strcmp(message->name, "grab")) s->grabbed = true;
        else if (!strcmp(message->name, "reposition")) {
            s->position = *(struct positioner *)wl_resource_get_user_data((Resource *)a[0].o);
            xdg_popup_send_repositioned(r, a[1].u);
            configure_popup(s);
        }
    } else if (iface == &zxdg_decoration_manager_v1_interface) {
        s = wl_resource_get_user_data((Resource *)a[1].o);
        if (!s || s->decoration) {
            wl_resource_post_error(r, ZXDG_TOPLEVEL_DECORATION_V1_ERROR_ALREADY_CONSTRUCTED, "Invalid decoration");
            return 0;
        }
        s->decoration = create(client, &zxdg_toplevel_decoration_v1_interface, 1, a[0].n, s, role_destroyed);
        s->decoration_dirty = true;
        if (s->configured) configure(s);
    } else if (iface == &zxdg_toplevel_decoration_v1_interface && s) {
        s->decoration_dirty = true;
        if (s->configured) configure(s);
    } else if (iface == &xdg_toplevel_interface && s && !strcmp(message->name, "set_minimized")) {
        if (s->mapped) (*env)->CallVoidMethod(env, service, minimize, (jlong)s->id);
    } else if (iface == &xdg_toplevel_interface && s &&
               (!strcmp(message->name, "set_fullscreen") || !strcmp(message->name, "unset_fullscreen") ||
                !strcmp(message->name, "set_maximized") || !strcmp(message->name, "unset_maximized"))) {
        if (strstr(message->name, "fullscreen")) s->fullscreen = message->name[0] == 's';
        if (s->configured) configure(s);
    } else if (iface == &xdg_toplevel_interface && s && !strcmp(message->name, "set_title")) {
        snprintf(s->title, sizeof(s->title), "%s", a[0].s);
        if (s->mapped) notify(s, true);
    } else if (iface == &wl_seat_interface && op == 0) {
        Resource *pointer = create(client, &wl_pointer_interface, wl_resource_get_version(r), a[0].n, NULL, unlink_resource);
        if (pointer) wl_list_insert(&pointers, wl_resource_get_link(pointer));
    } else if (iface == &wl_seat_interface && op == 1) {
        Resource *keyboard = create(client, &wl_keyboard_interface, wl_resource_get_version(r), a[0].n, NULL, unlink_resource);
        if (keyboard) {
            wl_list_insert(&keyboards, wl_resource_get_link(keyboard));
            send_keymap(keyboard);
        }
    } else if (iface == &wl_seat_interface && op == 2) {
        Resource *touch = create(client, &wl_touch_interface, wl_resource_get_version(r), a[0].n, NULL, unlink_resource);
        if (touch) wl_list_insert(&touches, wl_resource_get_link(touch));
    } else if (iface == &wl_data_device_manager_interface) {
        // GTK initializes its seat through the data device. No Android clipboard access.
        if (op == 0) create(client, &wl_data_source_interface, 1, a[0].n, NULL, NULL);
        else create(client, &wl_data_device_interface, 1, a[0].n, NULL, NULL);
    } else if (iface == &wl_data_device_interface && op == 1 && a[0].o) {
        wl_data_source_send_cancelled((Resource *)a[0].o);
    } else if (iface == &wl_seat_interface) {
        wl_resource_post_error(r, WL_SEAT_ERROR_MISSING_CAPABILITY, "Seat capability unavailable");
    }
    return 0;
}

static Resource *create(struct wl_client *client, const struct wl_interface *iface, int version,
                        uint32_t id, void *data, wl_resource_destroy_func_t destroy) {
    Resource *r = wl_resource_create(client, iface, version, id);
    if (!r) wl_client_post_no_memory(client);
    else wl_resource_set_dispatcher(r, requests, iface, data, destroy);
    return r;
}

static void bind_global(struct wl_client *client, void *iface, uint32_t version, uint32_t id) {
    Resource *r = create(client, iface, version, id, NULL, NULL);
    if (!r) return;
    if (iface == &wl_seat_interface) {
        wl_seat_send_capabilities(r, WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_TOUCH);
        if (version >= 2) wl_seat_send_name(r, "Android");
    } else if (iface == &wl_output_interface) {
        wl_output_send_geometry(r, 0, 0, 70, 140, WL_OUTPUT_SUBPIXEL_UNKNOWN, "Linoid", "Android", 0);
        wl_output_send_mode(r, WL_OUTPUT_MODE_CURRENT | WL_OUTPUT_MODE_PREFERRED, screen_width, screen_height, 0);
        if (version >= 2) { wl_output_send_scale(r, 1); wl_output_send_done(r); }
    }
}

static int dispatch(int fd, int events, void *data) {
    int result = wl_event_loop_dispatch(wl_display_get_event_loop(display), 0);
    wl_display_flush_clients(display);
    return result == 0;
}

static void shutdown_display(void) {
    if (!display) return;
    if (loop_fd >= 0) ALooper_removeFd(ALooper_forThread(), loop_fd);
    wl_display_destroy_clients(display);
    wl_display_destroy(display);
    display = NULL;
    (*env)->DeleteGlobalRef(env, service);
}

JNIEXPORT jboolean JNICALL Java_dev_linoid_compositor_DisplayService_begin(
        JNIEnv *e, jobject self, jint socket, jint width, jint height) {
    if (display || !(display = wl_display_create())) { close(socket); return false; }
    env = e;
    screen_width = width;
    screen_height = height;
    service = (*env)->NewGlobalRef(env, self);
    changed = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, self), "changed", "(J[BZ)V");
    minimize = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, self), "minimize", "(J)V");
    wl_list_init(&surfaces);
    wl_list_init(&pointers);
    wl_list_init(&keyboards);
    wl_list_init(&touches);
    loop_fd = -1;
    if (wl_display_add_socket_fd(display, socket)) {
        close(socket);
        shutdown_display();
        return false;
    }
#define GLOBAL(iface, version) wl_global_create(display, &iface, version, (void *)&iface, bind_global)
    if (wl_display_init_shm(display) || !GLOBAL(wl_compositor_interface, 4) || !GLOBAL(wl_subcompositor_interface, 1) ||
            !GLOBAL(xdg_wm_base_interface, 6) || !GLOBAL(zxdg_decoration_manager_v1_interface, 1) ||
            !GLOBAL(wl_seat_interface, 5) ||
            !GLOBAL(wl_data_device_manager_interface, 1) || !GLOBAL(wl_output_interface, 3)) {
        shutdown_display();
        return false;
    }
    loop_fd = wl_event_loop_get_fd(wl_display_get_event_loop(display));
    if (ALooper_addFd(ALooper_forThread(), loop_fd, 0, ALOOPER_EVENT_INPUT, dispatch, NULL) != 1) {
        shutdown_display();
        return false;
    }
    return true;
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_end(JNIEnv *e, jobject self) {
    shutdown_display();
}

static struct surface *find(jlong id) {
    if (!display) return NULL;
    struct surface *s;
    wl_list_for_each(s, &surfaces, link) if (s->id == id) return s;
    return NULL;
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_present(
        JNIEnv *e, jobject self, jlong id, jobject surface, jint w, jint h) {
    struct surface *s = find(id);
    if (!s) return;
    if (s->window) ANativeWindow_release(s->window);
    s->window = surface ? ANativeWindow_fromSurface(e, surface) : NULL;
    if (!s->window) return;
    if (w != s->requested_w || h != s->requested_h) {
        s->requested_w = w;
        s->requested_h = h;
        configure(s);
        wl_display_flush_clients(display);
    }
    draw(s);
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_closeWindow(JNIEnv *e, jobject self, jlong id) {
    struct surface *s = find(id);
    if (!s || !s->top) return;
    xdg_toplevel_send_close(s->top);
    wl_display_flush_clients(display);
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_disconnect(JNIEnv *e, jobject self, jlong id) {
    struct surface *s = find(id);
    if (s && s->top) wl_client_destroy(wl_resource_get_client(s->top));
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_suspendWindow(
        JNIEnv *e, jobject self, jlong id, jboolean suspended) {
    struct surface *s = find(id);
    if (!s || !s->mapped || s->suspended == suspended) return;
    s->suspended = suspended;
    if (suspended && s == focused) focus(NULL);
    else configure(s);
    if (!suspended) {
        draw(s);
        finish_frames(s);
    }
    wl_display_flush_clients(display);
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_focus(
        JNIEnv *e, jobject self, jlong id, jboolean active) {
    struct surface *s = find(id);
    if (!s || !s->mapped || (!active && s != focused)) return;
    focus(active ? s : NULL);
    wl_display_flush_clients(display);
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_key(
        JNIEnv *e, jobject self, jlong id, jint code, jint mods, jboolean down) {
    if (!focused || focused->id != id || code <= 0) return;
    Resource *keyboard;
    wl_resource_for_each(keyboard, &keyboards) {
        if (wl_resource_get_client(keyboard) != wl_resource_get_client(focused->resource)) continue;
        uint32_t serial = wl_display_next_serial(display);
        wl_keyboard_send_modifiers(keyboard, serial, mods, 0, 0, 0);
        wl_keyboard_send_key(keyboard, serial, now(), code, down);
    }
    wl_display_flush_clients(display);
}

static bool dismiss_popups(struct surface *s) {
    bool grabbed = false;
    struct surface *child;
    wl_list_for_each_reverse(child, &s->children, sibling) {
        if (!child->popup || child->dismissed) continue;
        grabbed |= dismiss_popups(child) || child->grabbed;
        child->dismissed = true;
        xdg_popup_send_popup_done(child->popup);
    }
    return grabbed;
}

// Retain the initial target through release, even if a menu opens during
// the press. An outside press dismissing a grabbed menu must not click through.
static struct surface *input_target(struct surface *root, float x, float y, bool begin, bool dismiss,
                                    wl_fixed_t *px, wl_fixed_t *py) {
    struct rect v = viewport(root);
    double rx = x * v.w, ry = y * v.h;
    struct surface *s = root;
    if (begin) {
        for (;;) {
            struct surface *child, *hit = NULL;
            wl_list_for_each_reverse(child, &s->children, sibling) {
                if (!child->popup || child->dismissed || !child->pixels) continue;
                struct rect menu = viewport(child);
                double mx = rx - (int64_t)child->x * s->scale, my = ry - (int64_t)child->y * s->scale;
                if (mx >= 0 && my >= 0 && mx < menu.w && my < menu.h) {
                    hit = child;
                    rx = mx;
                    ry = my;
                    break;
                }
            }
            if (!hit) break;
            s = hit;
        }
        if (dismiss && s == root && dismiss_popups(s)) {
            root->input_id = 0;
            draw(root);
            wl_display_flush_clients(display);
            return NULL;
        }
        root->input_id = s->id;
    } else {
        s = find(root->input_id);
        if (!s || root_surface(s) != root || s->dismissed) return NULL;
        for (struct surface *p = s; p != root; p = p->parent) {
            rx -= (int64_t)p->x * p->parent->scale;
            ry -= (int64_t)p->y * p->parent->scale;
        }
    }
    v = viewport(s);
    *px = wl_fixed_from_double((v.x + rx) / s->scale);
    *py = wl_fixed_from_double((v.y + ry) / s->scale);
    return s;
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_pointer(
        JNIEnv *e, jobject self, jlong id, jint action, jfloat x, jfloat y, jboolean right) {
    struct surface *s = find(id);
    if (!s || !s->mapped) return;
    wl_fixed_t px, py;
    s = input_target(s, x, y, action == AMOTION_EVENT_ACTION_DOWN, true, &px, &py);
    if (!s) return;
    Resource *p;
    uint32_t serial = wl_display_next_serial(display);
    wl_resource_for_each(p, &pointers) {
        if (wl_resource_get_client(p) != wl_resource_get_client(s->resource)) continue;
        if (action == AMOTION_EVENT_ACTION_DOWN) wl_pointer_send_enter(p, serial, s->resource, px, py);
        wl_pointer_send_motion(p, now(), px, py);
        if (action != AMOTION_EVENT_ACTION_MOVE)
            wl_pointer_send_button(p, serial, now(), right ? 0x111 : 0x110, action == AMOTION_EVENT_ACTION_DOWN);
        if (action == AMOTION_EVENT_ACTION_UP) wl_pointer_send_leave(p, serial, s->resource);
        if (wl_resource_get_version(p) >= 5) wl_pointer_send_frame(p);
    }
    wl_display_flush_clients(display);
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_scroll(
        JNIEnv *e, jobject self, jlong id, jfloat x, jfloat y, jfloat dx, jfloat dy, jboolean stop) {
    struct surface *s = find(id);
    if (!s || !s->mapped) return;
    struct rect v = viewport(s);
    wl_fixed_t delta[] = {wl_fixed_from_double(dy * v.h / s->scale),
                          wl_fixed_from_double(dx * v.w / s->scale)};
    unsigned axes = (delta[0] ? 1 : 0) | (delta[1] ? 2 : 0);
    if (stop ? !s->scroll_axes : !axes) return;
    wl_fixed_t px, py;
    struct surface *target = input_target(s, x, y, !s->scroll_axes, false, &px, &py);
    if (!target) { s->scroll_axes = 0; return; }
    uint32_t time = now();
    Resource *p;
    wl_resource_for_each(p, &pointers) {
        if (wl_resource_get_client(p) != wl_resource_get_client(s->resource)) continue;
        bool framed = wl_resource_get_version(p) >= WL_POINTER_FRAME_SINCE_VERSION;
        // Keep the pointer over the original scroll target; moving it on
        // every sample would also drag hover state across the application.
        if (!s->scroll_axes) {
            wl_pointer_send_enter(p, wl_display_next_serial(display), target->resource, px, py);
            if (framed) wl_pointer_send_frame(p);
        }
        if (framed) wl_pointer_send_axis_source(p, WL_POINTER_AXIS_SOURCE_FINGER);
        for (unsigned axis = 0; axis < 2; ++axis) {
            if (!stop && delta[axis]) wl_pointer_send_axis(p, time, axis, delta[axis]);
            if (stop && framed && (s->scroll_axes & (1u << axis))) wl_pointer_send_axis_stop(p, time, axis);
        }
        if (framed) wl_pointer_send_frame(p);
        if (stop) {
            wl_pointer_send_leave(p, wl_display_next_serial(display), target->resource);
            if (framed) wl_pointer_send_frame(p);
        }
    }
    s->scroll_axes = stop ? 0 : s->scroll_axes | axes;
    wl_display_flush_clients(display);
}

JNIEXPORT jboolean JNICALL Java_dev_linoid_compositor_DisplayService_supportsTouch(
        JNIEnv *e, jobject self, jlong id) {
    struct surface *s = find(id);
    if (!s || !s->mapped) return false;
    Resource *t;
    wl_resource_for_each(t, &touches)
        if (wl_resource_get_client(t) == wl_resource_get_client(s->resource)) return true;
    return false;
}

JNIEXPORT void JNICALL Java_dev_linoid_compositor_DisplayService_touch(
        JNIEnv *e, jobject self, jlong id, jint action, jint contact, jfloat x, jfloat y, jboolean frame) {
    struct surface *s = find(id);
    if (!s || !s->mapped) return;
    wl_fixed_t px, py;
    s = input_target(s, x, y, action == AMOTION_EVENT_ACTION_DOWN, true, &px, &py);
    if (!s) return;
    uint32_t time = now();
    Resource *t;
    wl_resource_for_each(t, &touches) {
        if (wl_resource_get_client(t) != wl_resource_get_client(s->resource)) continue;
        switch (action) {
            case AMOTION_EVENT_ACTION_DOWN:
            case AMOTION_EVENT_ACTION_POINTER_DOWN:
                wl_touch_send_down(t, wl_display_next_serial(display), time, s->resource, contact, px, py);
                break;
            case AMOTION_EVENT_ACTION_MOVE:
                wl_touch_send_motion(t, time, contact, px, py);
                break;
            case AMOTION_EVENT_ACTION_UP:
            case AMOTION_EVENT_ACTION_POINTER_UP:
                wl_touch_send_up(t, wl_display_next_serial(display), time, contact);
                break;
            case AMOTION_EVENT_ACTION_CANCEL:
                wl_touch_send_cancel(t);
                continue;
            default: continue;
        }
        if (frame) wl_touch_send_frame(t);
    }
    if (frame || action == AMOTION_EVENT_ACTION_CANCEL) wl_display_flush_clients(display);
}
