// A standalone Fedora client for checking XDG, shared buffers and pointer input.
#include <fcntl.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <wayland-client.h>
#include "xdg-shell-client-protocol.h"
#include "xdg-decoration-client-protocol.h"

static struct wl_compositor *compositor;
static struct wl_shm *shm;
static struct xdg_wm_base *wm;
static struct zxdg_decoration_manager_v1 *decorations;
static struct wl_surface *surface, *menu;
static struct wl_seat *seat;
static struct xdg_surface *xdg, *menu_xdg;
static struct xdg_popup *popup;
static bool over_menu;
static const uint32_t colors[] = {0x92f4c6, 0xffb95c, 0x96ccff};
static uint32_t accent = 0x92f4c6;
enum { SWATCH = 64 };
static struct xdg_toplevel *top;
static int width = 480, height = 640, x, y;
static bool done, pressed, configured;

static void released(void *data, struct wl_buffer *buffer) {
    (void)data;
    wl_buffer_destroy(buffer);
}

static void render(struct wl_surface *target, int width, int height) {
    if (!configured) return;
    char path[256];
    snprintf(path, sizeof(path), "%s/frame-XXXXXX", getenv("XDG_RUNTIME_DIR"));
    int fd = mkstemp(path);
    if (fd < 0) { perror("frame"); exit(1); }
    unlink(path);
    size_t bytes = width * height * 4;
    if (ftruncate(fd, bytes)) { perror("ftruncate"); exit(1); }
    uint32_t *pixels = mmap(NULL, bytes, PROT_WRITE | PROT_READ, MAP_SHARED, fd, 0);
    if (pixels == MAP_FAILED) { perror("mmap"); exit(1); }
    int unit = (width < height ? width : height) / 10 + 1;
    for (int j = 0; j < height; j++) {
        for (int i = 0; i < width; i++) {
            int dx = i - x, dy = j - y;
            int r = (dx * dx + dy * dy) / (unit * unit);
            uint32_t color = ((i / unit ^ j / unit) & 1) ? 0x102831 : 0x122d36;
            if (r < 9) color = 0x23474d;
            if (r < 5) color = pressed ? 0xffb95c : accent;
            if (r < 2) color = 0x102831;
            if (abs(dx) < unit / 8 || abs(dy) < unit / 8) color = 0xeffff9;
            if (target == menu)
                color = i % SWATCH < 3 || i % SWATCH >= SWATCH - 3 || j < 3 || j >= height - 3
                    ? 0x101b1e : colors[i / SWATCH];
            pixels[j * width + i] = 0xff000000 | color;
        }
    }
    munmap(pixels, bytes);
    struct wl_shm_pool *pool = wl_shm_create_pool(shm, fd, bytes);
    close(fd);
    struct wl_buffer *buffer = wl_shm_pool_create_buffer(pool, 0, width, height, width * 4, WL_SHM_FORMAT_XRGB8888);
    wl_shm_pool_destroy(pool);
    static const struct wl_buffer_listener listener = {released};
    wl_buffer_add_listener(buffer, &listener, NULL);
    wl_surface_attach(target, buffer, 0, 0);
    wl_surface_damage(target, 0, 0, width, height);
    wl_surface_commit(target);
}

static void paint(void) { render(surface, width, height); }

#define UNUSED __attribute__((unused))
static void configure(void *data UNUSED, struct xdg_surface *xdg, uint32_t serial) {
    xdg_surface_ack_configure(xdg, serial);
    if (xdg == menu_xdg) {
        render(menu, 3 * SWATCH, SWATCH);
        return;
    }
    configured = true;
    x = width / 2;
    y = height / 2;
    char title[96];
    snprintf(title, sizeof(title), "Wayland / %d x %d", width, height);
    xdg_toplevel_set_title(top, title);
    puts(title);
    paint();
}

static void size(void *data UNUSED, struct xdg_toplevel *t UNUSED, int w, int h, struct wl_array *states) {
    if (w > 0 && h > 0 && w <= 4096 && h <= 4096) { width = w; height = h; }
    uint32_t *flag;
    bool suspended = false, maximized = false;
    wl_array_for_each(flag, states) {
        if (*flag == XDG_TOPLEVEL_STATE_SUSPENDED) suspended = true;
        if (*flag == XDG_TOPLEVEL_STATE_MAXIMIZED) maximized = true;
    }
    fprintf(stderr, "Window %dx%d maximized=%d suspended=%d\n", w, h, maximized, suspended);
}
static void bounds(void *data UNUSED, struct xdg_toplevel *t UNUSED, int w UNUSED, int h UNUSED) {}
static void capabilities(void *data UNUSED, struct xdg_toplevel *t UNUSED, struct wl_array *caps UNUSED) {}
static void decorated(void *data UNUSED, struct zxdg_toplevel_decoration_v1 *d UNUSED, uint32_t mode) {
    fprintf(stderr, "Server decoration=%d\n", mode == ZXDG_TOPLEVEL_DECORATION_V1_MODE_SERVER_SIDE);
}
static void finish(void *data UNUSED, struct xdg_toplevel *t UNUSED) { done = true; }
static void ping(void *data UNUSED, struct xdg_wm_base *base, uint32_t serial) { xdg_wm_base_pong(base, serial); }
static void dismiss(void *data UNUSED, struct xdg_popup *p) {
    xdg_popup_destroy(p);
    xdg_surface_destroy(menu_xdg);
    wl_surface_destroy(menu);
    menu = NULL;
    menu_xdg = NULL;
    over_menu = false;
}
static void placement(void *data UNUSED, struct xdg_popup *p UNUSED, int a UNUSED, int b UNUSED,
                      int w UNUSED, int h UNUSED) {}
static void palette(uint32_t serial) {
    struct xdg_positioner *pos = xdg_wm_base_create_positioner(wm);
    xdg_positioner_set_size(pos, SWATCH * 3, SWATCH);
    xdg_positioner_set_anchor_rect(pos, x, y, 1, 1);
    xdg_positioner_set_gravity(pos, XDG_POSITIONER_GRAVITY_BOTTOM_RIGHT);
    xdg_positioner_set_constraint_adjustment(pos, XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_SLIDE_X |
                                             XDG_POSITIONER_CONSTRAINT_ADJUSTMENT_SLIDE_Y);
    menu = wl_compositor_create_surface(compositor);
    menu_xdg = xdg_wm_base_get_xdg_surface(wm, menu);
    static const struct xdg_surface_listener events = {configure};
    xdg_surface_add_listener(menu_xdg, &events, NULL);
    popup = xdg_surface_get_popup(menu_xdg, xdg, pos);
    xdg_positioner_destroy(pos);
    static const struct xdg_popup_listener listener = {.configure = placement, .popup_done = dismiss};
    xdg_popup_add_listener(popup, &listener, NULL);
    xdg_popup_grab(popup, seat, serial);
    wl_surface_commit(menu);
}
static void move(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t time UNUSED, wl_fixed_t a, wl_fixed_t b) {
    x = wl_fixed_to_int(a);
    y = wl_fixed_to_int(b);
    if (pressed) paint();
}
static void enter(void *data, struct wl_pointer *p, uint32_t serial, struct wl_surface *s UNUSED, wl_fixed_t a, wl_fixed_t b) {
    over_menu = s == menu;
    move(data, p, serial, a, b);
}
static void leave(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t serial UNUSED, struct wl_surface *s UNUSED) {}
static void click(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t serial UNUSED, uint32_t time UNUSED,
                  uint32_t key UNUSED, uint32_t state) {
    if (!state && over_menu && menu) {
        if (x >= 0 && x < 3 * SWATCH) accent = colors[x / SWATCH];
        dismiss(NULL, popup);
    } else if (state && key == 0x111 && !menu) palette(serial);
    pressed = state;
    paint();
}
static void axis(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t time UNUSED, uint32_t direction,
                 wl_fixed_t value) {
    int *pos = direction == WL_POINTER_AXIS_VERTICAL_SCROLL ? &y : &x;
    int limit = direction == WL_POINTER_AXIS_VERTICAL_SCROLL ? height : width;
    *pos = (*pos - wl_fixed_to_int(value) % limit + limit) % limit;
    paint();
}
static void frame(void *data UNUSED, struct wl_pointer *p UNUSED) {}
static void source(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t type UNUSED) {}
static void stop(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t time UNUSED, uint32_t axis UNUSED) {}
static void discrete(void *data UNUSED, struct wl_pointer *p UNUSED, uint32_t axis UNUSED, int32_t steps UNUSED) {}
static void contact(void *data UNUSED, struct wl_touch *t UNUSED, uint32_t time UNUSED,
                    int32_t id UNUSED, wl_fixed_t a, wl_fixed_t b) {
    x = wl_fixed_to_int(a);
    y = wl_fixed_to_int(b);
}
static void down(void *data, struct wl_touch *t, uint32_t serial UNUSED, uint32_t time,
                 struct wl_surface *s UNUSED, int32_t id, wl_fixed_t a, wl_fixed_t b) {
    pressed = true;
    contact(data, t, time, id, a, b);
}
static void up(void *data UNUSED, struct wl_touch *t UNUSED, uint32_t serial UNUSED,
               uint32_t time UNUSED, int32_t id UNUSED) { pressed = false; }
static void touch_frame(void *data UNUSED, struct wl_touch *t UNUSED) { paint(); }
static void cancel(void *data UNUSED, struct wl_touch *t UNUSED) { pressed = false; paint(); }
static void caps(void *data UNUSED, struct wl_seat *seat, uint32_t mask) {
    static const struct wl_pointer_listener events = {.enter = enter, .leave = leave, .motion = move, .button = click,
        .axis = axis, .frame = frame, .axis_source = source, .axis_stop = stop, .axis_discrete = discrete};
    static const struct wl_touch_listener fingers = {.down = down, .up = up, .motion = contact,
        .frame = touch_frame, .cancel = cancel};
    if (mask & WL_SEAT_CAPABILITY_POINTER) wl_pointer_add_listener(wl_seat_get_pointer(seat), &events, NULL);
    if (mask & WL_SEAT_CAPABILITY_TOUCH) wl_touch_add_listener(wl_seat_get_touch(seat), &fingers, NULL);
}
static void seat_name(void *data UNUSED, struct wl_seat *seat UNUSED, const char *name UNUSED) {}
static void global(void *data UNUSED, struct wl_registry *r, uint32_t name, const char *iface, uint32_t v UNUSED) {
    if (!strcmp(iface, "wl_compositor")) compositor = wl_registry_bind(r, name, &wl_compositor_interface, 1);
    if (!strcmp(iface, "wl_shm")) shm = wl_registry_bind(r, name, &wl_shm_interface, 1);
    if (!strcmp(iface, "xdg_wm_base")) {
        wm = wl_registry_bind(r, name, &xdg_wm_base_interface, v < 6 ? v : 6);
        static const struct xdg_wm_base_listener events = {ping};
        xdg_wm_base_add_listener(wm, &events, NULL);
    }
    if (!strcmp(iface, "zxdg_decoration_manager_v1"))
        decorations = wl_registry_bind(r, name, &zxdg_decoration_manager_v1_interface, 1);
    if (!strcmp(iface, "wl_seat")) {
        seat = wl_registry_bind(r, name, &wl_seat_interface, v < 5 ? v : 5);
        static const struct wl_seat_listener events = {.capabilities = caps, .name = seat_name};
        wl_seat_add_listener(seat, &events, NULL);
    }
}
static void removed(void *data UNUSED, struct wl_registry *r UNUSED, uint32_t name UNUSED) {}

int main(void) {
    struct wl_display *display = wl_display_connect(NULL);
    if (!display) { perror("Wayland connection"); return 1; }
    struct wl_registry *registry = wl_display_get_registry(display);
    const struct wl_registry_listener globals = {global, removed};
    wl_registry_add_listener(registry, &globals, NULL);
    if (wl_display_roundtrip(display) < 0 || !compositor || !wm || !shm) return 1;
    surface = wl_compositor_create_surface(compositor);
    xdg = xdg_wm_base_get_xdg_surface(wm, surface);
    const struct xdg_surface_listener events = {configure};
    xdg_surface_add_listener(xdg, &events, NULL);
    top = xdg_surface_get_toplevel(xdg);
    const struct xdg_toplevel_listener window = {.configure = size, .close = finish,
        .configure_bounds = bounds, .wm_capabilities = capabilities};
    xdg_toplevel_add_listener(top, &window, NULL);
    if (decorations) {
        static const struct zxdg_toplevel_decoration_v1_listener listener = {.configure = decorated};
        struct zxdg_toplevel_decoration_v1 *dec = zxdg_decoration_manager_v1_get_toplevel_decoration(decorations, top);
        zxdg_toplevel_decoration_v1_add_listener(dec, &listener, NULL);
    }
    xdg_toplevel_set_app_id(top, "dev.linoid.Window");
    wl_surface_commit(surface);
    while (!done && wl_display_dispatch(display) >= 0) {}
    wl_display_disconnect(display);
    return !done;
}
