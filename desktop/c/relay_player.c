/* One in-window player, owned exclusively by the Relay event loop. */
#include <lean/lean.h>
#include <mpv/client.h>
#include <mpv/render.h>
#include <stdint.h>

static mpv_handle *player;
static mpv_render_context *renderer;
static int loaded;

static void close_player(void) {
    if (renderer) mpv_render_context_free(renderer);
    if (player) mpv_terminate_destroy(player);
    renderer = NULL;
    player = NULL;
    loaded = 0;
}

static int open_player(const char *path) {
    close_player();
    player = mpv_create();
    if (!player) return -1;
    mpv_set_option_string(player, "config", "no");
    mpv_set_option_string(player, "load-scripts", "no");
    mpv_set_option_string(player, "sub-auto", "no");
    mpv_set_option_string(player, "audio-file-auto", "no");
    mpv_set_option_string(player, "vo", "libmpv");
    mpv_set_option_string(player, "keep-open", "yes");
    mpv_set_option_string(player, "image-display-duration", "inf");
    mpv_set_option_string(player, "osd-level", "0");
    if (mpv_initialize(player) < 0) return -1;
    mpv_render_param init[] = {
        {MPV_RENDER_PARAM_API_TYPE, MPV_RENDER_API_TYPE_SW}, {0}
    };
    if (mpv_render_context_create(&renderer, player, init) < 0) return -1;
    const char *args[] = {"loadfile", path, NULL};
    return mpv_command_async(player, 0, args);
}

/* Empty = unchanged, one byte = error. Frames use Relay's u16le width/height + RGBA. */
static lean_object *frame(unsigned action, const char *path, uint32_t target_ms) {
    if (action == 1 && open_player(path) < 0) goto fail;
    if (action == 2) close_player();
    if (!player) goto unchanged;
    if (action == 3) {
        int eof = 0;
        mpv_get_property(player, "eof-reached", MPV_FORMAT_FLAG, &eof);
        if (eof) mpv_command_string(player, "seek 0 absolute");
        mpv_command_string(player, eof ? "set pause no" : "cycle pause");
    }
    if (action == 4) mpv_command_string(player, "seek -5 relative exact");
    if (action == 5) mpv_command_string(player, "seek 5 relative exact");
    if (action == 6) {
        double seconds = target_ms / 1000.0;
        mpv_node args[] = {
            {.format = MPV_FORMAT_STRING, .u.string = "seek"},
            {.format = MPV_FORMAT_DOUBLE, .u.double_ = seconds},
            {.format = MPV_FORMAT_STRING, .u.string = "absolute+exact"}
        };
        mpv_node_list list = {.num = 3, .values = args};
        mpv_node command = {.format = MPV_FORMAT_NODE_ARRAY, .u.list = &list};
        mpv_command_node(player, &command, NULL);
    }
    for (;;) {
        mpv_event *ev = mpv_wait_event(player, 0);
        if (ev->event_id == MPV_EVENT_NONE) break;
        if (ev->event_id == MPV_EVENT_FILE_LOADED) loaded = 1;
        if (ev->event_id == MPV_EVENT_END_FILE || ev->error < 0) goto fail;
    }
    if (!loaded || !(mpv_render_context_update(renderer) & MPV_RENDER_UPDATE_FRAME)) goto unchanged;
    int64_t w = 0, h = 0;
    mpv_get_property(player, "dwidth", MPV_FORMAT_INT64, &w);
    mpv_get_property(player, "dheight", MPV_FORMAT_INT64, &h);
    if (w < 1 || h < 1 || w > 65535 || h > 65535) goto unchanged;
    int64_t longest = w > h ? w : h;
    if (longest > 2048) {
        w = w * 2048 / longest;
        h = h * 2048 / longest;
    }
    if (!w || !h) goto fail;
    int size[] = {(int)w, (int)h}, block = 0;
    size_t stride = w * 4, len = 4 + stride * h;
    lean_object *buf = lean_alloc_sarray(1, len, len);
    uint8_t *p = lean_sarray_cptr(buf);
    p[0] = w; p[1] = w >> 8; p[2] = h; p[3] = h >> 8;
    mpv_render_param params[] = {
        {MPV_RENDER_PARAM_SW_SIZE, size}, {MPV_RENDER_PARAM_SW_FORMAT, "rgb0"},
        {MPV_RENDER_PARAM_SW_STRIDE, &stride}, {MPV_RENDER_PARAM_SW_POINTER, p + 4},
        {MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME, &block}, {0}
    };
    if (mpv_render_context_render(renderer, params) < 0) {
        lean_dec(buf);
        goto fail;
    }
    for (size_t i = 7; i < len; i += 4) p[i] = 255;
    return buf;
fail:
    close_player();
    return lean_alloc_sarray(1, 1, 1);
unchanged:
    return lean_alloc_sarray(1, 0, 0);
}

LEAN_EXPORT lean_obj_res relay_player(uint32_t action, b_lean_obj_arg path, uint32_t target_ms, lean_obj_arg world) {
    (void)world;
    return lean_io_result_mk_ok(frame(action, lean_string_cstr(path), target_ms));
}

/* Playback properties can change without a new video frame (notably pause). */
LEAN_EXPORT lean_obj_res relay_player_property(uint32_t key, lean_obj_arg world) {
    (void)world;
    uint32_t value = 0;
    if (player && loaded) {
        if (key == 2) {
            int paused = 0;
            mpv_get_property(player, "pause", MPV_FORMAT_FLAG, &paused);
            value = paused;
        } else {
            double seconds = 0;
            mpv_get_property(player, key ? "duration" : "time-pos", MPV_FORMAT_DOUBLE, &seconds);
            if (seconds > 0 && seconds < UINT32_MAX / 1000)
                value = (uint32_t)(seconds * 1000 + 0.5);
        }
    }
    return lean_io_result_mk_ok(lean_box_uint32(value));
}
