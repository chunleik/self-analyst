package com.selfanalyst.llm.cli;

import java.util.Objects;

/**
 * Sanitized CLI provider failure containing only a fixed machine code, never stderr text,
 * command arguments, environment variables, or prompt content.
 */
public final class CliException extends RuntimeException {
    public enum Code {
        CLI_NOT_FOUND("cli_not_found"),
        CLI_INVALID_COMMAND("cli_invalid_command"),
        CLI_AUTH_REQUIRED("cli_auth_required"),
        CLI_MODEL_NOT_FOUND("cli_model_not_found"),
        CLI_RATE_LIMIT("cli_rate_limit"),
        CLI_TIMEOUT("cli_timeout"),
        CLI_CANCELLED("cli_cancelled"),
        CLI_PROTOCOL("cli_protocol"),
        CLI_RESPONSE_LIMIT("cli_response_limit"),
        CLI_EXEC_FAILED("cli_exec_failed"),
        UNSUPPORTED_DISCOVERY("unsupported_discovery"),
        IMAGE_UNSUPPORTED("CHAT_IMAGE_UNSUPPORTED");

        private final String wireCode;

        Code(String wireCode) {
            this.wireCode = wireCode;
        }

        public String wireCode() {
            return wireCode;
        }
    }

    private final Code code;

    public CliException(Code code) {
        super(Objects.requireNonNull(code, "code").wireCode());
        this.code = code;
    }

    public Code code() {
        return code;
    }

    public String wireCode() {
        return code.wireCode();
    }
}
