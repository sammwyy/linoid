// Feed Core source demand, not audio. Never open a microphone for an idle
// or muted source. Subscribing before the initial query avoids lost opens.
#include <pulse/pulseaudio.h>
#include <unistd.h>

static void source(pa_context *ctx, const pa_source_info *info, int end, void *data) {
    (void)ctx;
    (void)data;
    if (end > 0) return;
    char active = info && info->state == PA_SOURCE_RUNNING && !info->mute ? '1' : '0';
    if (write(STDOUT_FILENO, &active, 1) != 1) _exit(1);
}

static void refresh(pa_context *ctx) {
    pa_operation *op = pa_context_get_source_info_by_name(ctx, "microphone", source, NULL);
    if (!op) _exit(1);
    pa_operation_unref(op);
}

static void changed(pa_context *ctx, pa_subscription_event_type_t type, uint32_t index, void *data) {
    (void)type;
    (void)index;
    (void)data;
    refresh(ctx);
}

static void state(pa_context *ctx, void *data) {
    pa_context_state_t status = pa_context_get_state(ctx);
    if (!PA_CONTEXT_IS_GOOD(status)) pa_mainloop_quit(data, 1);
    if (status != PA_CONTEXT_READY) return;
    pa_context_set_subscribe_callback(ctx, changed, NULL);
    pa_operation *op = pa_context_subscribe(ctx, PA_SUBSCRIPTION_MASK_SOURCE, NULL, NULL);
    if (!op) _exit(1);
    pa_operation_unref(op);
    refresh(ctx);
}

int main(void) {
    pa_mainloop *loop = pa_mainloop_new();
    pa_context *ctx = pa_context_new(pa_mainloop_get_api(loop), "Linoid audio");
    if (!ctx) return 1;
    pa_context_set_state_callback(ctx, state, loop);
    if (pa_context_connect(ctx, NULL, PA_CONTEXT_NOAUTOSPAWN, NULL) < 0) return 1;
    pa_mainloop_run(loop, NULL);
    return 1;
}
