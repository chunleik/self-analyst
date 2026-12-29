package com.selfanalyst.ontology;

import com.selfanalyst.i18n.Lang;
import com.selfanalyst.wiki.WikiSummaryPipeline;
import com.selfanalyst.wiki.usage.BudgetExceededException;
import com.selfanalyst.wiki.usage.LlmUnavailableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.selfanalyst.ontology.Ontology.*;
import static org.junit.jupiter.api.Assertions.*;

class OntologyClarificationServiceTest {
    @TempDir Path root;
    private final Instant t0 = Instant.parse("2026-12-25T02:00:00Z");

    private Entity activity(String id, String title) {
        return new Entity(id, "activity", title, "summary " + title, List.of(), "wiki", "entry:" + id,
                t0, t0.plusSeconds(3600), List.of(new Evidence("wiki:" + id + "/f1", title, true)), Map.of());
    }

    private OntologyService newOntology(Entity... activities) {
        return new OntologyService(new OntologyStore(root.resolve("ontology.db")),
                () -> new Snapshot(List.of(activities), List.of(), Map.of("wiki", "current", "memory", "current")));
    }

    @Test void fullClarificationFlowFreeTextRevisitApplyAndUndo() {
        try (var ontology = newOntology(
                activity("a1", "FOAF ontology design"),
                activity("a2", "Daily report metrics"),
                activity("a3", "Team chat sync"))) {
            Entity existing = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of());
            List<String> promptsSeen = new ArrayList<>();
            AtomicInteger calls = new AtomicInteger();

            String startJson = """
                    {
                      "questions": [
                        {
                          "id": "q1", "category": "Cluster", "prompt": "Where does FOAF belong?",
                          "activityIds": ["a1", "fabricated-id"],
                          "options": [
                            {"key": "sa", "title": "SelfAnalyst", "description": "Assign to SelfAnalyst", "recommended": true},
                            {"key": "new", "title": "New project", "description": "Create new", "recommended": false}
                          ]
                        },
                        {
                          "id": "q2", "category": "Misc", "prompt": "Fold chat sync?",
                          "activityIds": ["a2", "a3"],
                          "options": [
                            {"key": "fold", "title": "Fold chat", "description": "Fold a3", "recommended": true},
                            {"key": "keep", "title": "Keep all", "description": "Keep", "recommended": false}
                          ]
                        }
                      ]
                    }
                    """;
            String proposalJson = """
                    {
                      "newProjects": [{"clientKey": "new:1", "name": "Metrics", "description": "Report", "aliases": ["metrics"]}],
                      "assignments": [
                        {"activityId": "a1", "projectId": "%s"},
                        {"activityId": "a2", "projectId": "new:1"}
                      ],
                      "dismissedActivityIds": ["a3"],
                      "aliasAdditions": [{"projectId": "%s", "alias": "FOAF"}],
                      "newPreferences": ["Ontology research belongs to SelfAnalyst"]
                    }
                    """.formatted(existing.id(), existing.id());

            OntologyClarificationService.LlmCompleter stub = new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    promptsSeen.add(prompt);
                    int n = calls.getAndIncrement();
                    if (n == 0) return startJson;
                    if (n == 1) return "{\"intent\":\"answer\",\"reply\":\"\",\"answerSummary\":\"Put FOAF into SelfAnalyst\"}";
                    return proposalJson;
                }
            };

            var service = new OntologyClarificationService(ontology, stub, Lang.chinese());
            var started = service.start();
            assertNotNull(started.sessionId());
            assertEquals(2, started.totalQuestions());
            // Fabricated activityId must be stripped by whitelist validation
            assertEquals(1, started.questions().getFirst().activities().size());
            assertEquals("a1", started.questions().getFirst().activities().getFirst().id());

            var afterQ1 = service.answer(started.sessionId(), "q1", "sa", "");
            assertNull(afterQ1.proposal());
            assertEquals(1, afterQ1.stepIndex());

            // Revisit q1 with free text
            var revisited = service.answer(started.sessionId(), "q1", "", "Put FOAF into SelfAnalyst");
            assertEquals(1, revisited.answers().size());
            assertEquals("Put FOAF into SelfAnalyst", revisited.answers().getFirst().freeText());

            // Answer q2 -> generates validated proposal
            var ready = service.answer(started.sessionId(), "q2", "fold", "");
            assertNotNull(ready.proposal());
            assertEquals(3, ready.proposal().totalActivities());
            assertEquals(1, ready.proposal().newProjects().size());
            assertEquals(1, ready.proposal().dismissedActivities().size());
            assertEquals(1, ready.proposal().newPreferences().size());
            // Ensure no mutation happened before explicit apply
            assertEquals(3, ontology.workspace().pendingCount());

            var applied = service.apply(started.sessionId());
            assertEquals(2, applied.assignedCount());
            assertEquals(1, applied.dismissedCount());
            assertEquals(1, applied.createdProjects().size());
            assertEquals(0, ontology.workspace().pendingCount());
            assertEquals(1, ontology.workspace().preferences().size());

            // Undo rolls back cleanly
            service.undo(applied.undoToken());
            assertEquals(3, ontology.workspace().pendingCount());
            assertTrue(ontology.workspace().preferences().isEmpty());

            // Second undo on expired token throws 409 conflict
            var ex = assertThrows(OntologyClarificationService.ClarificationException.class,
                    () -> service.undo(applied.undoToken()));
            assertEquals(409, ex.status());
            assertTrue(promptsSeen.get(2).contains("Put FOAF into SelfAnalyst"));
        }
    }

    @Test void retriesMalformedJsonOnceAndRejectsFabricatedProposalIds() {
        try (var ontology = newOntology(activity("a1", "Task one"))) {
            AtomicInteger calls = new AtomicInteger();
            String validStart = """
                    ```json
                    {"questions":[{"id":"q1","category":"C","prompt":"Pick","activityIds":["a1"],
                    "options":[{"key":"k1","title":"Opt1","description":"d","recommended":true},{"key":"k2","title":"Opt2","description":"d","recommended":false}]}]}
                    ```
                    """;
            OntologyClarificationService.LlmCompleter stub = new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    int n = calls.getAndIncrement();
                    if (n == 0) return "not json at all";
                    if (n == 1) return validStart;
                    return "{\"assignments\":[{\"activityId\":\"fake-id\",\"projectId\":\"fake-proj\"}]}";
                }
            };
            var service = new OntologyClarificationService(ontology, stub, Lang.english());
            var started = service.start();
            assertEquals(1, started.totalQuestions());
            assertEquals(2, calls.get());

            var ex = assertThrows(OntologyClarificationService.ClarificationException.class,
                    () -> service.answer(started.sessionId(), "q1", "k1", ""));
            assertEquals(502, ex.status());
            assertEquals(1, ontology.workspace().pendingCount());
        }
    }

    @Test void degradesGracefullyWhenLlmUnavailableOrBudgetExhausted() {
        try (var ontology = newOntology(activity("a1", "Task one"))) {
            var noLlm = new OntologyClarificationService(ontology, null, Lang.chinese());
            assertFalse(noLlm.isLlmAvailable());
            var unavailable = assertThrows(OntologyClarificationService.ClarificationException.class, noLlm::start);
            assertEquals(503, unavailable.status());
            assertEquals("ontology.clarify.llmUnavailable", unavailable.errorCode());

            var budgetBlocked = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new BudgetExceededException("budget");
                }
            }, Lang.chinese());
            var ex = assertThrows(OntologyClarificationService.ClarificationException.class, budgetBlocked::start);
            assertEquals(503, ex.status());
            assertEquals("ontology.clarify.budgetExceeded", ex.errorCode());

            var llmDown = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new LlmUnavailableException();
                }
            }, Lang.chinese());
            var unavailableEx = assertThrows(OntologyClarificationService.ClarificationException.class, llmDown::start);
            assertEquals(503, unavailableEx.status());
            assertEquals("ontology.clarify.llmUnavailable", unavailableEx.errorCode());
        }
    }

    @Test void compactsLargePromptFiltersLongMemoryProjectsAndMapsShortIds() {
        List<Entity> entities = new ArrayList<>();
        List<String> realActivityIds = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String realId = Ontology.stableId("activity", "entry-" + i);
            realActivityIds.add(realId);
            entities.add(new Entity(realId, "activity", "Work task " + i, "Long summary ".repeat(15),
                    List.of(), "wiki", "entry:" + i, t0.plusSeconds(i * 3600L), t0.plusSeconds((i + 1) * 3600L),
                    List.of(), Map.of()));
        }
        String longMemoryNote = "这是一段明显超过六十个字符的长期记忆背景说明文字，用来描述文件采集边界、浏览器标题限制与时间统计口径说明，而不是简洁的工作项目名称，不应塞入项目列表。";
        entities.add(new Entity(Ontology.stableId("memory", "long-note"), "project", longMemoryNote, longMemoryNote,
                List.of(), "memory", "memory:long", null, null, List.of(), Map.of()));
        entities.add(new Entity(Ontology.stableId("memory", "short-proj"), "project", "ShortMemoryProj", "ShortMemoryProj",
                List.of(), "memory", "memory:short", null, null, List.of(), Map.of()));

        try (var ontology = new OntologyService(new OntologyStore(root.resolve("ontology.db")),
                () -> new Snapshot(entities, List.of(), Map.of("wiki", "current", "memory", "current")))) {
            Entity manual = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of("sa"));
            List<String> prompts = new ArrayList<>();
            List<Duration> timeouts = new ArrayList<>();
            AtomicInteger calls = new AtomicInteger();

            OntologyClarificationService.LlmCompleter stub = new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    prompts.add(prompt);
                    timeouts.add(timeout);
                    if (calls.getAndIncrement() == 0) {
                        return """
                                {"questions":[{"id":"q1","category":"Cluster","prompt":"Group task?",
                                "activityIds":["A1","A2"],"options":[
                                {"key":"k1","title":"SelfAnalyst","description":"Assign","recommended":true},
                                {"key":"k2","title":"Misc","description":"Fold","recommended":false}]}]}
                                """;
                    }
                    return """
                            {"newProjects":[],"assignments":[{"activityId":"A1","projectId":"P1"}],
                            "dismissedActivityIds":["A2"],"aliasAdditions":[{"projectId":"P1","alias":"Task39"}],
                            "newPreferences":["Use short IDs cleanly"]}
                            """;
                }
            };

            var service = new OntologyClarificationService(ontology, stub, Lang.chinese());
            var started = service.start();
            assertEquals(Duration.ofSeconds(120), timeouts.getFirst());
            assertEquals(30, started.pendingCount());

            String startPrompt = prompts.getFirst();
            // Prompt uses short aliases (A1..A30, P1..P2) rather than 73-char SHA-256 IDs
            assertTrue(startPrompt.contains("\"id\":\"A1\""));
            assertTrue(startPrompt.contains("\"id\":\"A30\""));
            assertFalse(startPrompt.contains("\"id\":\"A31\""));
            assertFalse(startPrompt.contains("activity:"));
            assertFalse(startPrompt.contains("memory:"));
            assertFalse(startPrompt.contains(manual.id()));
            // Long memory prose is excluded while manual and short memory projects remain
            assertTrue(startPrompt.contains("SelfAnalyst"));
            assertTrue(startPrompt.contains("ShortMemoryProj"));
            assertFalse(startPrompt.contains(longMemoryNote));

            // Resolved session view exposes real activity IDs back to callers
            String newestRealId = realActivityIds.get(39);
            assertEquals(newestRealId, started.questions().getFirst().activities().getFirst().id());

            var ready = service.answer(started.sessionId(), "q1", "k1", "");
            assertNotNull(ready.proposal());
            assertEquals(manual.id(), ready.proposal().projectGroups().getFirst().projectId());
            assertEquals(newestRealId, ready.proposal().projectGroups().getFirst().activities().getFirst().id());

            var applied = service.apply(started.sessionId());
            assertEquals(1, applied.assignedCount());
            assertEquals(1, applied.dismissedCount());
        }
    }

    @Test void distinguishesTimeoutAndTransportFailuresFromUnconfiguredModel() {
        try (var ontology = newOntology(activity("a1", "Task one"))) {
            var timedOut = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new WikiSummaryPipeline.CallFailure(WikiSummaryPipeline.FailureKind.TIMEOUT, "WIKI_MODEL_TIMEOUT", false);
                }
            }, Lang.chinese());
            var timeoutEx = assertThrows(OntologyClarificationService.ClarificationException.class, timedOut::start);
            assertEquals(504, timeoutEx.status());
            assertEquals("ontology.clarify.timeout", timeoutEx.errorCode());

            var transportErr = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new WikiSummaryPipeline.CallFailure(WikiSummaryPipeline.FailureKind.TRANSPORT, "WIKI_MODEL_HTTP_502", false);
                }
            }, Lang.chinese());
            var transportEx = assertThrows(OntologyClarificationService.ClarificationException.class, transportErr::start);
            assertEquals(503, transportEx.status());
            assertEquals("ontology.clarify.requestFailed", transportEx.errorCode());

            var budgetFailure = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new WikiSummaryPipeline.CallFailure(WikiSummaryPipeline.FailureKind.GLOBAL_BUDGET, "BUDGET", true);
                }
            }, Lang.chinese());
            var budgetEx = assertThrows(OntologyClarificationService.ClarificationException.class, budgetFailure::start);
            assertEquals(503, budgetEx.status());
            assertEquals("ontology.clarify.budgetExceeded", budgetEx.errorCode());

            var genericErr = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new RuntimeException("unexpected socket error");
                }
            }, Lang.chinese());
            var genericEx = assertThrows(OntologyClarificationService.ClarificationException.class, genericErr::start);
            assertEquals(503, genericEx.status());
            assertEquals("ontology.clarify.requestFailed", genericEx.errorCode());
        }
    }

    @Test void followUpQuestionExplainsInPlaceWithoutAdvancingAndSanitizesInternalShortCodes() {
        try (var ontology = newOntology(
                activity("act-linked", "Existing test1 benchmark"),
                activity("act-1", "AI assistant conversation"),
                activity("act-2", "Ontology docs editing"))) {
            Entity proj = ontology.saveEntity(null, "project", "test1", "Sandbox test project", List.of("t1"));
            ontology.assignActivity("act-linked", proj.id());

            List<String> prompts = new ArrayList<>();
            AtomicInteger calls = new AtomicInteger();

            OntologyClarificationService.LlmCompleter stub = new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    prompts.add(prompt);
                    return switch (calls.getAndIncrement()) {
                        case 0 -> """
                                {
                                  "questions": [
                                    {
                                      "id": "q1",
                                      "category": "AI助手（A1）",
                                      "inferredProject": "本体与语义网（A1）",
                                      "prompt": "以下 AI 助手相关活动（A1、A2）是否整体归入项目 test1 (P1) ？",
                                      "activityIds": ["A1"],
                                      "options": [
                                        {"key": "assign", "title": "全部归入 P1", "description": "归入项目 P1，不影响 A100 型号词", "recommended": true},
                                        {"key": "skip", "title": "暂不归入", "description": "保持未分类", "recommended": false}
                                      ]
                                    },
                                    {
                                      "id": "q2",
                                      "category": "文档",
                                      "prompt": "文档类活动怎么归类？",
                                      "activityIds": ["A2"],
                                      "options": [
                                        {"key": "assign", "title": "归入 P1", "description": "归入 test1", "recommended": true},
                                        {"key": "skip", "title": "跳过", "description": "保留", "recommended": false}
                                      ]
                                    }
                                  ]
                                }
                                """;
                        case 1 -> """
                                {
                                  "intent": "followup",
                                  "reply": "P1（即 test1）是你手工创建的项目，描述为 Sandbox test project，目前关联了 1 条记录（Existing test1 benchmark）。",
                                  "answerSummary": ""
                                }
                                """;
                        case 2 -> """
                                {
                                  "intent": "answer",
                                  "reply": "",
                                  "answerSummary": "不要归入 P1，新建 AI 工具项目"
                                }
                                """;
                        default -> """
                                {
                                  "newProjects": [{"clientKey": "new:1", "name": "AI Tools", "description": "AI chats", "aliases": []}],
                                  "assignments": [
                                    {"activityId": "A1", "projectId": "new:1"},
                                    {"activityId": "A2", "projectId": "P1"}
                                  ],
                                  "dismissedActivityIds": [],
                                  "aliasAdditions": [],
                                  "newPreferences": ["文档活动归入 P1"]
                                }
                                """;
                    };
                }
            };

            var service = new OntologyClarificationService(ontology, stub, Lang.chinese());
            var started = service.start();
            var q1 = started.questions().getFirst();
            // Start prompt passes existing project context (description + sampleActivities) and two-step project-name-first instructions
            assertTrue(prompts.getFirst().contains("Sandbox test project"));
            assertTrue(prompts.getFirst().contains("Existing test1 benchmark"));
            assertTrue(prompts.getFirst().contains("inferredProject"));
            // Internal short codes are sanitized out of user-facing text while legitimate words like A100 stay intact
            assertEquals("AI助手", q1.category());
            assertEquals("本体与语义网", q1.inferredProject());
            assertEquals("以下 AI 助手相关活动是否整体归入项目 test1？", q1.prompt());
            assertEquals("全部归入 test1", q1.options().getFirst().title());
            assertEquals("归入项目 test1，不影响 A100 型号词", q1.options().getFirst().description());
            assertTrue(q1.followUps().isEmpty());

            // Asking a follow-up question stays on q1 without advancing stepIndex or recording an answer
            var afterFollowUp = service.answer(started.sessionId(), "q1", "", "test1 是什么");
            assertEquals(0, afterFollowUp.stepIndex());
            assertTrue(afterFollowUp.answers().isEmpty());
            assertEquals(1, afterFollowUp.questions().getFirst().followUps().size());
            var followUp = afterFollowUp.questions().getFirst().followUps().getFirst();
            assertEquals("test1 是什么", followUp.userText());
            assertFalse(followUp.assistantReply().contains("P1"));
            assertTrue(followUp.assistantReply().contains("test1"));
            // Follow-up prompt supplied local project metadata and linked activity sample
            assertTrue(prompts.get(1).contains("Sandbox test project"));
            assertTrue(prompts.get(1).contains("Existing test1 benchmark"));

            // Submitting an actual free-text decision advances to q2 with sanitized summary
            var afterDecision = service.answer(started.sessionId(), "q1", "", "不要归入 test1，新建 AI 工具项目");
            assertEquals(1, afterDecision.stepIndex());
            assertEquals(1, afterDecision.answers().size());
            assertEquals("不要归入 test1，新建 AI 工具项目", afterDecision.answers().getFirst().label());

            // Answering q2 with preset option produces proposal with sanitized preference rule and forwarded inferredProject
            var ready = service.answer(started.sessionId(), "q2", "assign", "");
            assertNotNull(ready.proposal());
            assertTrue(prompts.get(3).contains("本体与语义网"));
            assertEquals(List.of("文档活动归入 test1"), ready.proposal().newPreferences());
        }
    }
}
