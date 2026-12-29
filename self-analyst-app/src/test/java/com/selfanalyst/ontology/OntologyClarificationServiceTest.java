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
                                "activityIds":["C1","C2"],"options":[
                                {"key":"k1","title":"SelfAnalyst","description":"Assign","recommended":true},
                                {"key":"k2","title":"Misc","description":"Fold","recommended":false}]}]}
                                """;
                    }
                    return """
                            {"newProjects":[],"assignments":[{"activityId":"C1","projectId":"P1"}],
                            "dismissedActivityIds":["C2"],"aliasAdditions":[{"projectId":"P1","alias":"Task39"}],
                            "newPreferences":["Use short IDs cleanly"]}
                            """;
                }
            };

            var service = new OntologyClarificationService(ontology, stub, Lang.chinese());
            var started = service.start();
            assertEquals(Duration.ofSeconds(120), timeouts.getFirst());
            assertEquals(40, started.pendingCount());

            String startPrompt = prompts.getFirst();
            // Prompt uses short cluster aliases (C1..C30, P1..P2) rather than 73-char SHA-256 IDs
            assertTrue(startPrompt.contains("\"id\":\"C1\""));
            assertTrue(startPrompt.contains("\"id\":\"C30\""));
            assertFalse(startPrompt.contains("\"id\":\"C31\""));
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
                                      "category": "AI助手（C1）",
                                      "inferredProject": "本体与语义网（C1）",
                                      "prompt": "以下 AI 助手相关活动（C1、C2）是否整体归入项目 test1 (P1) ？",
                                      "activityIds": ["C1"],
                                      "options": [
                                        {"key": "assign", "title": "全部归入 P1", "description": "归入项目 P1，不影响 A100 型号词", "recommended": true},
                                        {"key": "skip", "title": "暂不归入", "description": "保持未分类", "recommended": false}
                                      ]
                                    },
                                    {
                                      "id": "q2",
                                      "category": "文档",
                                      "prompt": "文档类活动怎么归类？",
                                      "activityIds": ["C2"],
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
                                    {"activityId": "C1", "projectId": "new:1"},
                                    {"activityId": "C2", "projectId": "P1"}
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

    @Test void clustersLargeSameTitleHistoryAndFansOutAtomicallyWithUndo() {
        List<Entity> activities = new ArrayList<>();
        for (int i = 0; i < 35; i++) {
            activities.add(new Entity("alpha-" + i, "activity", "Alpha sprint", "Sprint work", List.of(),
                    "wiki", "e:alpha:" + i, t0.plusSeconds(i * 3600L), t0.plusSeconds((i + 1) * 3600L), List.of(), Map.of()));
        }
        for (int i = 0; i < 10; i++) {
            activities.add(new Entity("beta-" + i, "activity", "Beta review", "Review work", List.of(),
                    "wiki", "e:beta:" + i, t0.plusSeconds(i * 3600L), t0.plusSeconds((i + 1) * 3600L), List.of(), Map.of()));
        }
        try (var ontology = new OntologyService(new OntologyStore(root.resolve("ontology-cluster.db")),
                () -> new Snapshot(activities, List.of(), Map.of("wiki", "current", "memory", "current")))) {
            Entity proj = ontology.saveEntity(null, "project", "Alpha", "", List.of());
            List<String> prompts = new ArrayList<>();
            AtomicInteger calls = new AtomicInteger();
            var service = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    prompts.add(prompt);
                    if (calls.getAndIncrement() == 0) {
                        return """
                                {"questions":[{"id":"q1","category":"Work","prompt":"Assign Alpha and Beta?",
                                "activityIds":["C1","C2"],"options":[
                                {"key":"ok","title":"Assign","description":"d","recommended":true},
                                {"key":"no","title":"Skip","description":"d","recommended":false}]}]}
                                """;
                    }
                    return """
                            {"newProjects":[],"assignments":[{"activityId":"C1","projectId":"P1"}],
                            "dismissedActivityIds":["C2"],"aliasAdditions":[],"newPreferences":[]}
                            """;
                }
            }, Lang.chinese());

            var started = service.start();
            assertEquals(45, started.pendingCount());
            assertTrue(prompts.getFirst().contains("\"id\":\"C1\""));
            assertTrue(prompts.getFirst().contains("\"id\":\"C2\""));
            assertFalse(prompts.getFirst().contains("\"id\":\"C3\""));
            assertEquals(45, started.questions().getFirst().totalActivityCount());
            assertEquals(12, started.questions().getFirst().activities().size());

            var ready = service.answer(started.sessionId(), "q1", "ok", "");
            assertNotNull(ready.proposal());
            assertEquals(45, ready.proposal().totalActivities());
            assertEquals(35, ready.proposal().projectGroups().getFirst().totalCount());
            assertEquals(10, ready.proposal().dismissedCount());

            var applied = service.apply(started.sessionId());
            assertEquals(35, applied.assignedCount());
            assertEquals(10, applied.dismissedCount());
            assertEquals(0, ontology.workspace().pendingCount());

            service.undo(applied.undoToken());
            assertEquals(45, ontology.workspace().pendingCount());
            assertEquals(0, ontology.workspace().dismissedCount());
            assertNotNull(proj);
        }
    }

    @Test void secondStageAliasAndNewProjectFanOutSkipsRejectedPairs() {
        try (var ontology = newOntology(
                activity("a1", "Alpha planning"),
                activity("a2", "Zephyr sync notes"),
                activity("a3", "Zephyr deployment"),
                activity("a4", "Phoenix prototype"))) {
            Entity existing = ontology.saveEntity(null, "project", "CoreApp", "", List.of());
            // Reject a3 from CoreApp so second-stage alias fan-out must skip a3
            ontology.decide("a3", "relatedTo", existing.id(), "reject");

            AtomicInteger calls = new AtomicInteger();
            var service = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    if (calls.getAndIncrement() == 0) {
                        return """
                                {"questions":[{"id":"q1","category":"Cluster","prompt":"Group?",
                                "activityIds":["C1"],"options":[
                                {"key":"ok","title":"Accept","description":"d","recommended":true},
                                {"key":"no","title":"Skip","description":"d","recommended":false}]}]}
                                """;
                    }
                    return """
                            {"newProjects":[{"clientKey":"new:1","name":"Phoenix","description":"Lab","aliases":[]}],
                            "assignments":[{"activityId":"C1","projectId":"P1"}],
                            "dismissedActivityIds":[],
                            "aliasAdditions":[{"projectId":"P1","alias":"Zephyr"}],
                            "newPreferences":[]}
                            """;
                }
            }, Lang.chinese());

            var started = service.start();
            var ready = service.answer(started.sessionId(), "q1", "ok", "");
            var proposal = ready.proposal();
            assertNotNull(proposal);
            // a1 directly assigned + a2 alias-matched to CoreApp (a3 rejected, skipped!) + a4 new-project matched to Phoenix
            assertEquals(3, proposal.totalActivities());
            assertEquals(2, proposal.aliasMatchedCount());
            var applied = service.apply(started.sessionId());
            assertEquals(3, applied.assignedCount());
            assertEquals(1, ontology.workspace().pendingCount());
        }
    }

    @Test void deferredActivitiesPersistAndAreExcludedFromNextStart() {
        try (var ontology = newOntology(
                activity("a1", "Active task"),
                activity("a2", "Unclear mixed task"))) {
            AtomicInteger calls = new AtomicInteger();
            var service = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    return switch (calls.getAndIncrement()) {
                        case 0 -> """
                                {"questions":[{"id":"q1","category":"Work","prompt":"What to do?",
                                "activityIds":["C1","C2"],"options":[
                                {"key":"defer","title":"Defer mixed","description":"d","recommended":true},
                                {"key":"skip","title":"Skip","description":"d","recommended":false}]}]}
                                """;
                        case 1 -> """
                                {"newProjects":[],"assignments":[],"dismissedActivityIds":[],
                                "deferredActivityIds":["C2"],"aliasAdditions":[],"newPreferences":[]}
                                """;
                        default -> """
                                {"questions":[{"id":"q1","category":"Work","prompt":"Only active left?",
                                "activityIds":["C1"],"options":[
                                {"key":"k1","title":"Opt1","description":"d","recommended":true},
                                {"key":"k2","title":"Opt2","description":"d","recommended":false}]}]}
                                """;
                    };
                }
            }, Lang.chinese());

            var started = service.start();
            var ready = service.answer(started.sessionId(), "q1", "defer", "");
            assertEquals(1, ready.proposal().deferredCount());
            var applied = service.apply(started.sessionId());
            assertEquals(1, applied.deferredCount());
            assertEquals(1, ontology.workspace().deferredCount());
            assertEquals(1, ontology.workspace().pendingCount());

            var second = service.start();
            assertEquals(1, second.pendingCount());
            assertEquals("a1", second.questions().getFirst().activities().getFirst().id());
        }
    }

    @Test void applyPreferencesMatchesByRulesForbidsNewProjectsAndHandlesNoRulesOrZeroHits() {
        try (var ontology = newOntology(
                activity("a1", "Docs maintenance"),
                activity("a2", "Docs maintenance"),
                activity("a3", "Random chat"))) {
            Entity proj = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of());

            // 1. Empty preferences -> 400 ontology.clarify.noPreferences
            var emptyPrefs = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    throw new AssertionError("LLM must not be called without saved rules");
                }
            }, Lang.chinese());
            var noPrefsEx = assertThrows(OntologyClarificationService.ClarificationException.class,
                    emptyPrefs::applyPreferences);
            assertEquals(400, noPrefsEx.status());
            assertEquals("ontology.clarify.noPreferences", noPrefsEx.errorCode());

            // Add a preference rule
            ontology.applyBatch(new BatchPlan(List.of(), List.of(), List.of(), List.of("Docs go to SelfAnalyst")));

            // 2. Zero hits returns empty proposal without mutating or keeping session
            var zeroHit = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    return "{\"assignments\":[],\"dismissedActivityIds\":[],\"deferredActivityIds\":[],\"aliasAdditions\":[],\"matchedRules\":[]}";
                }
            }, Lang.chinese());
            var emptyRes = zeroHit.applyPreferences();
            assertNull(emptyRes.sessionId());
            assertNotNull(emptyRes.proposal());
            assertEquals(0, emptyRes.proposal().totalActivities());
            assertEquals(3, ontology.workspace().pendingCount());

            // 3. Rejects newProjects in rules mode
            var forbidNew = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    return """
                            {"newProjects":[{"clientKey":"new:1","name":"Forbidden","description":"","aliases":[]}],
                            "assignments":[{"activityId":"C1","projectId":"new:1"}],
                            "dismissedActivityIds":[],"deferredActivityIds":[],"aliasAdditions":[],"matchedRules":[]}
                            """;
                }
            }, Lang.chinese());
            var badEx = assertThrows(OntologyClarificationService.ClarificationException.class,
                    forbidNew::applyPreferences);
            assertEquals(502, badEx.status());
            assertEquals("ontology.clarify.invalidModelOutput", badEx.errorCode());

            // 4. Cluster fan-out hit applies atomically and supports undo
            var hitService = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    return """
                            {"assignments":[{"activityId":"C1","projectId":"P1"}],
                            "dismissedActivityIds":["C2"],"deferredActivityIds":[],
                            "aliasAdditions":[],"matchedRules":["Docs go to SelfAnalyst"]}
                            """;
                }
            }, Lang.chinese());
            var preview = hitService.applyPreferences();
            assertNotNull(preview.sessionId());
            assertEquals(3, preview.proposal().totalActivities());
            assertEquals(2, preview.proposal().projectGroups().getFirst().totalCount());
            assertEquals(List.of("Docs go to SelfAnalyst"), preview.proposal().matchedRules());
            assertEquals(3, ontology.workspace().pendingCount());

            var applied = hitService.apply(preview.sessionId());
            assertEquals(2, applied.assignedCount());
            assertEquals(1, applied.dismissedCount());
            assertEquals(0, ontology.workspace().pendingCount());

            hitService.undo(applied.undoToken());
            assertEquals(3, ontology.workspace().pendingCount());
            assertNotNull(proj);
        }
    }

    @Test void exposesBoundedDescriptionAndAvailableEvidenceInSnippetsAndFollowUpPrompt() {
        String longDesc = "详细摘要正文 ".repeat(100); // > 500 code points
        String longEvidence = "VS Code — " + "x".repeat(220);
        Entity a1 = new Entity("e1", "activity", "企业平台与 AI 编程协作", longDesc, List.of(), "wiki", "entry:e1",
                t0, t0.plusSeconds(3600),
                List.of(
                        new Evidence("wiki:e1/f1", "  VS Code — OntologyClarificationService.java  ", true),
                        new Evidence("wiki:e1/f2", "vs code — ontologyclarificationservice.java", true),
                        new Evidence("wiki:e1/f3", "Unavailable secret clue", false),
                        new Evidence("wiki:e1/f4", "   ", true),
                        new Evidence("wiki:e1/f5", "Chrome — PR #188 Review", true),
                        new Evidence("wiki:e1/f6", longEvidence, true),
                        new Evidence("wiki:e1/f7", "Terminal — mvn test", true),
                        new Evidence("wiki:e1/f8", "Notion — 需求文档", true),
                        new Evidence("wiki:e1/f9", "Sixth clue must be trimmed", true)
                ), Map.of());
        Entity a2 = new Entity("e2", "activity", "日常杂项沟通", "简短聊天摘要", List.of(), "wiki", "entry:e2",
                t0.plusSeconds(3600), t0.plusSeconds(7200),
                List.of(new Evidence("wiki:e2/f1", "WeChat — 闲聊", true),
                        new Evidence("wiki:e2/f2", "Filtered", false)), Map.of());
        Entity a3 = new Entity("e3", "activity", "待观察探索", "暂留记录摘要", List.of(), "wiki", "entry:e3",
                t0.plusSeconds(7200), t0.plusSeconds(10800),
                List.of(new Evidence("wiki:e3/f1", "Chrome — 新工具调研", true)), Map.of());

        try (var ontology = newOntology(a1, a2, a3)) {
            Entity proj = ontology.saveEntity(null, "project", "SelfAnalyst", "", List.of());
            List<String> prompts = new ArrayList<>();
            AtomicInteger calls = new AtomicInteger();

            var service = new OntologyClarificationService(ontology, new OntologyClarificationService.LlmCompleter() {
                @Override public boolean available() { return true; }
                @Override public String complete(String prompt, Duration timeout) {
                    prompts.add(prompt);
                    return switch (calls.getAndIncrement()) {
                        case 0 -> """
                                {"questions":[{"id":"q1","category":"Work","prompt":"如何归类这些记录？",
                                "activityIds":["e1","e2","e3"],"options":[
                                {"key":"ok","title":"确认方案","description":"d","recommended":true},
                                {"key":"no","title":"跳过","description":"d","recommended":false}]}]}
                                """;
                        case 1 -> """
                                {"intent":"followup","reply":"这条记录主要是 SelfAnalyst 本体预览开发。","answerSummary":""}
                                """;
                        default -> """
                                {"newProjects":[],"assignments":[{"activityId":"e1","projectId":"%s"}],
                                "dismissedActivityIds":["e2"],"deferredActivityIds":["e3"],
                                "aliasAdditions":[],"newPreferences":[]}
                                """.formatted(proj.id());
                    };
                }
            }, Lang.chinese());

            // 5-arg backward-compatible constructor defaults description & evidence cleanly
            var compat = new OntologyClarificationService.ActivitySnippet("x", "Title", t0, t0.plusSeconds(60), List.of("App"));
            assertEquals("", compat.description());
            assertTrue(compat.evidence().isEmpty());

            var started = service.start();
            var snippet1 = started.questions().getFirst().activities().getFirst();
            assertEquals("e1", snippet1.id());
            assertEquals(500, snippet1.description().codePointCount(0, snippet1.description().length()));
            assertEquals(5, snippet1.evidence().size());
            assertEquals("VS Code — OntologyClarificationService.java", snippet1.evidence().get(0));
            assertEquals("Chrome — PR #188 Review", snippet1.evidence().get(1));
            assertEquals(160, snippet1.evidence().get(2).codePointCount(0, snippet1.evidence().get(2).length()));
            assertEquals("Terminal — mvn test", snippet1.evidence().get(3));
            assertEquals("Notion — 需求文档", snippet1.evidence().get(4));
            assertTrue(snippet1.evidence().stream().noneMatch(e -> e.contains("Unavailable") || e.contains("Sixth")));

            // Follow-up prompt carries date, bounded summary (<=300), and bounded available evidence (<=4, each <=120)
            var followUp = service.answer(started.sessionId(), "q1", "", "这条记录具体内容是什么？");
            assertEquals(0, followUp.stepIndex());
            String followPrompt = prompts.get(1);
            assertTrue(followPrompt.contains("\"date\":\"2026-12-25\""));
            assertTrue(followPrompt.contains("\"summary\":\""));
            assertTrue(followPrompt.contains("VS Code — OntologyClarificationService.java"));
            assertTrue(followPrompt.contains("Terminal — mvn test"));
            assertFalse(followPrompt.contains("Unavailable secret clue"));
            assertFalse(followPrompt.contains("Notion — 需求文档"), "5th clue must be trimmed in follow-up prompt");
            assertFalse(followPrompt.contains("x".repeat(121)), "follow-up evidence must be clipped to 120 chars");

            // Proposal snippets for projectGroups, dismissedActivities, deferredActivities carry description & available evidence
            var ready = service.answer(started.sessionId(), "q1", "ok", "");
            var proposal = ready.proposal();
            assertNotNull(proposal);
            var groupSnippet = proposal.projectGroups().getFirst().activities().getFirst();
            assertEquals(500, groupSnippet.description().codePointCount(0, groupSnippet.description().length()));
            assertEquals(5, groupSnippet.evidence().size());

            var dismissedSnippet = proposal.dismissedActivities().getFirst();
            assertEquals("简短聊天摘要", dismissedSnippet.description());
            assertEquals(List.of("WeChat — 闲聊"), dismissedSnippet.evidence());

            var deferredSnippet = proposal.deferredActivities().getFirst();
            assertEquals("暂留记录摘要", deferredSnippet.description());
            assertEquals(List.of("Chrome — 新工具调研"), deferredSnippet.evidence());
        }
    }
}
