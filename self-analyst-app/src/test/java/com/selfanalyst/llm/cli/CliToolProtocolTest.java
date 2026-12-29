package com.selfanalyst.llm.cli;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.model.ToolChoice;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CliToolProtocolTest {
    private static ToolSchema sampleTool(String name) {
        return ToolSchema.builder()
                .name(name)
                .description("Test tool " + name)
                .parameters(Map.of("type", "object", "properties", Map.of("q", Map.of("type", "string"))))
                .build();
    }

    @Test void plainRenderOmitsToolContractAndPassesTextThrough() {
        var rendered = CliToolProtocol.render(List.of(
                Msg.builder().role(MsgRole.SYSTEM).textContent("System rule").build(),
                Msg.builder().role(MsgRole.USER).textContent("Summarize today").build()),
                List.of(), null, "abc123");
        assertFalse(rendered.toolsEnabled());
        assertNull(rendered.openTag());
        assertTrue(rendered.promptText().contains("System rule"));
        assertTrue(rendered.promptText().contains("Summarize today"));

        var parser = new CliToolProtocol.StreamParser(rendered);
        StringBuilder out = new StringBuilder();
        parser.feed("{\"summary\":", out::append);
        parser.feed("\"ok\"}", out::append);
        var done = parser.finish();
        assertEquals("{\"summary\":\"ok\"}", out.toString() + done.trailingText());
        assertTrue(done.toolCalls().isEmpty());
    }

    @Test void streamingParserHidesSplitNonceTagsAndExtractsValidatedToolCalls() {
        var rendered = CliToolProtocol.render(List.of(
                Msg.builder().role(MsgRole.USER).textContent("Check events").build()),
                List.of(sampleTool("queryEvents")), new ToolChoice.Auto(), "deadbeef0102");
        assertTrue(rendered.toolsEnabled());

        var parser = new CliToolProtocol.StreamParser(rendered);
        StringBuilder visible = new StringBuilder();
        parser.feed("Checking now... <sa_tool", visible::append);
        parser.feed("_call_deadbeef0102>{\"name\":\"queryEvents\",\"arguments\":{\"q\":\"today\"}}</sa_tool_call_", visible::append);
        parser.feed("deadbeef0102>", visible::append);
        var done = parser.finish();

        assertEquals("Checking now... ", visible.toString() + done.trailingText());
        assertEquals(1, done.toolCalls().size());
        assertEquals("queryEvents", done.toolCalls().getFirst().getName());
        assertEquals("today", done.toolCalls().getFirst().getInput().get("q"));
    }

    @Test void rejectsUnknownToolMalformedJsonAndUnclosedTag() {
        var rendered = CliToolProtocol.render(List.of(
                Msg.builder().role(MsgRole.USER).textContent("Hi").build()),
                List.of(sampleTool("queryEvents")), null, "112233445566");

        var unknownParser = new CliToolProtocol.StreamParser(rendered);
        unknownParser.feed("<sa_tool_call_112233445566>{\"name\":\"shellExec\",\"arguments\":{}}</sa_tool_call_112233445566>", s -> {});
        assertEquals(CliException.Code.CLI_PROTOCOL,
                assertThrows(CliException.class, unknownParser::finish).code());

        var badJsonParser = new CliToolProtocol.StreamParser(rendered);
        badJsonParser.feed("<sa_tool_call_112233445566>{bad json}</sa_tool_call_112233445566>", s -> {});
        assertEquals(CliException.Code.CLI_PROTOCOL,
                assertThrows(CliException.class, badJsonParser::finish).code());

        var unclosedParser = new CliToolProtocol.StreamParser(rendered);
        unclosedParser.feed("<sa_tool_call_112233445566>{\"name\":\"queryEvents\"}", s -> {});
        assertEquals(CliException.Code.CLI_PROTOCOL,
                assertThrows(CliException.class, unclosedParser::finish).code());
    }
}
