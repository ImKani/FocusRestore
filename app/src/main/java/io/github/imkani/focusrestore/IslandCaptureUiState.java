/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) ImKani. FocusRestore — https://github.com/ImKani/FocusRestore
 */
package io.github.imkani.focusrestore;

import java.io.IOException;

/** 捕获页状态只在主线程修改；后台仅用请求的失效标记避免发起尚未开始的旧命令。 */
final class IslandCaptureUiState<B> {
    enum Command { POLL, START, END }
    enum EndResult {
        ENDED, REJECTED, UNKNOWN;

        static EndResult fromReply(int bytes, int value) throws IOException {
            if (bytes == 0) return UNKNOWN;
            if (bytes == Integer.BYTES) {
                if (value == 0) return REJECTED;
                if (value == 1) return ENDED;
            }
            throw new IOException("CAPTURE_END_REPLY_INVALID");
        }
    }

    static final class Request<B> {
        final Command command;
        final B registration;
        final long generation;
        private volatile boolean valid = true;

        Request(Command command, B registration, long generation) {
            this.command = command;
            this.registration = registration;
            this.generation = generation;
        }

        boolean valid() { return valid; }
    }

    private boolean conversionEnabled;
    private boolean bound;
    private boolean resumed;
    private boolean destroyed;
    private Request<B> inFlight;
    private B registration;
    private IslandCaptureRuntime.Status status;
    private int previewCount = -1;

    boolean setConversionEnabled(boolean enabled) {
        if (conversionEnabled == enabled) return false;
        conversionEnabled = enabled;
        invalidate();
        return true;
    }

    void bind() { bound = true; invalidate(); }
    void unbind() { bound = false; invalidate(); }
    void resume() { resumed = true; }
    void pause() { resumed = false; invalidate(); }
    void destroy() { destroyed = true; unbind(); }

    boolean conversionEnabled() { return conversionEnabled; }
    boolean pageActive() { return conversionEnabled && bound && resumed && !destroyed; }
    boolean idle() { return pageActive() && inFlight == null; }
    boolean active() { return status != null && status.ready && status.generation > 0; }
    boolean canStart() { return idle() && registration != null && status != null && status.ready && !active(); }
    boolean canEnd() { return idle() && registration != null && active(); }
    boolean canOpenRecent() { return canEnd() && previewCount > 0; }
    B registration() { return registration; }
    IslandCaptureRuntime.Status status() { return status; }
    int previewCount() { return previewCount; }

    Request<B> begin(Command command) {
        if (!idle() || (command == Command.START && !canStart()) || (command == Command.END && !canEnd())) return null;
        B target = command == Command.POLL ? null : registration;
        long generation = 0;
        if (command == Command.START) generation = status.epoch;
        if (command == Command.END) generation = status.generation;
        inFlight = new Request<>(command, target, generation);
        return inFlight;
    }

    boolean complete(Request<B> request, B observed, B current,
            IslandCaptureRuntime.Status live, int count) {
        if (request != inFlight) return false;
        inFlight = null;
        if (!request.valid || !pageActive()) return false;
        if (observed != current || (request.command != Command.POLL && request.registration != observed)) {
            discardRegistration(current);
            return false;
        }
        if (observed == registration && status != null && live != null && live.epoch < status.epoch) return false;
        registration = observed;
        status = observed == null ? null : live;
        previewCount = active() ? count : -1;
        return true;
    }

    boolean discardRegistration(B current) {
        if (registration == current) return false;
        clearSnapshot();
        if (inFlight != null && inFlight.command != Command.POLL) inFlight.valid = false;
        return true;
    }

    private void invalidate() {
        clearSnapshot();
        // 等已发出的命令退场再轮询，避免切页或重开时不断堆积 IPC。
        if (inFlight != null) inFlight.valid = false;
    }

    private void clearSnapshot() {
        registration = null;
        status = null;
        previewCount = -1;
    }
}
