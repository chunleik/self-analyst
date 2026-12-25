package com.selfanalyst.ontology;

import com.selfanalyst.i18n.Lang;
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
                    return calls.getAndIncrement() == 0 ? startJson : proposalJson;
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
            assertTrue(promptsSeen.get(1).contains("Put FOAF into SelfAnalyst"));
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
            assertEquals(503, assertThrows(OntologyClarificationService.ClarificationException.class, llmDown::start).status());
        }
    }
}
