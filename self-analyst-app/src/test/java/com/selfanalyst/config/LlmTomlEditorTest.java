package com.selfanalyst.config;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LlmTomlEditorTest {
    @Test void preservesUnrelatedTextAndQuotedValues() {
        String text = "# 中文\r\n[\"llm\"] # 连接\r\n\"model\" = 'old=#'  # 模型\r\n"
                + "[file]\r\nwatch.paths='D:\\资料'\r\n[other]\r\ntext=\"\"\"\nmodel='fake'\n\"\"\"\r\n";
        String edited = LlmTomlEditor.edit(text, Map.of("llm.model", "new"));
        assertEquals(text.replace("'old=#'", "\"new\""), edited);
        String added = LlmTomlEditor.edit(text, Map.of("llm.temperature", "0.4"));
        assertTrue(added.contains("temperature = 0.4\r\n"));
        assertEquals("0.4", TomlSupport.parseAndFlatten(added).get("llm.temperature"));
    }
    @Test void dottedKeysAndRemovalPreserveComment() {
        String text = "llm.\"model\"='old' # keep\nllm.temperature=0.3\n";
        var changes = new LinkedHashMap<String, String>(); changes.put("llm.model", null);
        String edited = LlmTomlEditor.edit(text, changes);
        assertEquals(" # keep\nllm.temperature=0.3\n", edited);
        assertEquals("x", TomlSupport.parseAndFlatten(LlmTomlEditor.edit(text, Map.of("llm.model", "x"))).get("llm.model"));
    }
    @Test void emptyExplicitClearAndUnsafeInput() {
        assertEquals("llm.api-key = \"\"\n", LlmTomlEditor.edit("", Map.of("llm.api-key", "")));
        assertThrows(IllegalArgumentException.class, () -> LlmTomlEditor.edit("[llm]\nmodel=\"\"\"long\nmodel\"\"\"", Map.of("llm.model", "x")));
        assertThrows(IllegalArgumentException.class, () -> LlmTomlEditor.edit("", Map.of("events.port", "1234")));
        assertThrows(RuntimeException.class, () -> LlmTomlEditor.edit("[invalid", Map.of("llm.model", "x")));
    }
    @Test void multipleEditsDoNotChangeOtherValues() {
        String text = "[llm]\nmodel='x'\ntemperature=0.7\n[unknown]\nvalue=['a','b']\n";
        String result = LlmTomlEditor.edit(text, Map.of("llm.model", "y", "llm.temperature", "1.0", "llm.proxy", "http://127.0.0.1:7897"));
        assertTrue(result.endsWith("[unknown]\nvalue=['a','b']\n"));
        assertEquals("1", TomlSupport.parseAndFlatten(result).get("llm.temperature"));
        assertEquals("http://127.0.0.1:7897", TomlSupport.parseAndFlatten(result).get("llm.proxy"));
    }
    @Test void editsCliKeysWithoutClobberingApiKeyOrComments() {
        String text = "# keep\n[llm]\nmodel='gpt-4o'\ntemperature=0.7\n";
        String edited = LlmTomlEditor.edit(text, Map.of(
                "llm.provider", "cli",
                "llm.cli-backend", "antigravity",
                "llm.cli-command", "C:\\Tools\\agy.exe",
                "llm.cli-model", "gemini-4-neon"));
        assertTrue(edited.startsWith("# keep\n"));
        var flat = TomlSupport.parseAndFlatten(edited);
        assertEquals("cli", flat.get("llm.provider"));
        assertEquals("antigravity", flat.get("llm.cli-backend"));
        assertEquals("C:\\Tools\\agy.exe", flat.get("llm.cli-command"));
        assertEquals("gemini-4-neon", flat.get("llm.cli-model"));
        assertEquals("gpt-4o", flat.get("llm.model"));
        assertEquals("0.7", flat.get("llm.temperature"));
    }
}
