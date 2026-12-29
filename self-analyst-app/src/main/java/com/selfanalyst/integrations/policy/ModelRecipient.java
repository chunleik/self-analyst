package com.selfanalyst.integrations.policy;

import com.selfanalyst.config.LlmSettings;
import com.selfanalyst.llm.cli.CliBackend;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/** Recipient identity excludes credentials, local CLI paths and model ids, but includes the logical target. */
public final class ModelRecipient {
    private ModelRecipient() {}
    public static String from(LlmSettings settings) {
        return normalize(settings.requestBaseUrl());
    }
    public static String normalize(String target) {
        try {
            URI uri = URI.create(target).normalize();
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
            if ("cli".equals(scheme)) {
                if (host == null || !CliBackend.isSupported(host) || uri.getPort() != -1
                        || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null)
                    throw new IllegalArgumentException();
                String rawPath = uri.getRawPath();
                if (rawPath != null && !rawPath.isEmpty() && !rawPath.equals("/"))
                    throw new IllegalArgumentException();
                return "cli://" + CliBackend.normalizeId(host);
            }
            if (!Set.of("http", "https").contains(scheme) || host == null || uri.getUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalArgumentException();
            int port = uri.getPort();
            if (scheme.equals("https") && port == 443 || scheme.equals("http") && port == 80) port = -1;
            // Preserve escaped separators: /tenant%2Fother and /tenant/other can route to different recipients.
            String path = uri.getRawPath() == null ? "" : uri.getRawPath().replaceAll("/+$", "");
            String authority = new URI(scheme, null, host, port, null, null, null).toASCIIString();
            return URI.create(authority + path).toASCIIString();
        } catch (Exception failure) {
            throw new IllegalArgumentException("MAIL_MODEL_TARGET_INVALID");
        }
    }
}
