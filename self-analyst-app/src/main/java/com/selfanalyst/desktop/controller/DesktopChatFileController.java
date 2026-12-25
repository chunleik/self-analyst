package com.selfanalyst.desktop.controller;

import com.selfanalyst.desktop.store.ChatFileStore;
import io.javalin.http.Context;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Localhost binary upload & draft removal endpoints for chat file attachments. */
public final class DesktopChatFileController {

    private final ChatFileStore files;

    public DesktopChatFileController(ChatFileStore files) {
        this.files = files;
    }

    public void upload(Context ctx) {
        try {
            String rawHeader = ctx.header("X-File-Name");
            String filename = rawHeader == null ? null : URLDecoder.decode(rawHeader, StandardCharsets.UTF_8);
            var uploaded = files.upload(ctx.pathParam("id"), ctx.req().getInputStream(), filename, ctx.contentType());
            ctx.status(201).json(uploaded);
        } catch (IllegalArgumentException | IOException failure) {
            error(ctx, failure, 400);
        }
    }

    public void delete(Context ctx) {
        try {
            files.removeDraft(ctx.pathParam("id"), ctx.pathParam("file"));
            ctx.status(204);
        } catch (IllegalArgumentException failure) {
            error(ctx, failure, 400);
        }
    }

    private static void error(Context ctx, Exception failure, int status) {
        String detail = failure.getMessage() == null || failure.getMessage().isBlank()
                ? "File unavailable, unsupported, or corrupt"
                : failure.getMessage();
        ctx.status(status).json(Map.of(
                "error", detail,
                "errorCode", "error.chat.fileInvalid"));
    }
}
