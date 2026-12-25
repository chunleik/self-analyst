package com.selfanalyst.ontology;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.i18n.Lang;
import com.selfanalyst.wiki.usage.BudgetExceededException;
import com.selfanalyst.wiki.usage.LlmUnavailableException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import static com.selfanalyst.ontology.Ontology.*;

/**
 * Orchestrates bounded, privacy-safe conversational clarification sessions over PlainTask.
 * The model only proposes questions and drafts; all mutations require explicit user confirmation.
 */
public final class OntologyClarificationService {
    private static final int MAX_SESSIONS = 8;
    private static final int MAX_PENDING_ACTIVITIES = 60;
    private static final int MAX_QUESTIONS = 4;
    private static final int MAX_PREFERENCE_CHARS = 3000;
    private static final Duration SESSION_TTL = Duration.ofMinutes(30);
    private static final Duration LLM_TIMEOUT = Duration.ofSeconds(45);

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    static {
        JSON.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(16).maxStringLength(16000).build());
    }

    public interface LlmCompleter {
        boolean available();
        String complete(String prompt, Duration timeout);
    }

    public static LlmCompleter fromAgent(SelfAnalystAgent agent) {
        if (agent == null) return null;
        return new LlmCompleter() {
            @Override public boolean available() {
                return agent.isLlmAvailable() && !agent.isBudgetBlocked();
            }
            @Override public String complete(String prompt, Duration timeout) {
                try (var task = agent.plainTask()) {
                    return task.complete(prompt, timeout);
                }
            }
        };
    }

    public static final class ClarificationException extends RuntimeException {
        private final int status;
        private final String errorCode;
        public ClarificationException(int status, String errorCode, String message) {
            super(message);
            this.status = status;
            this.errorCode = errorCode;
        }
        public int status() { return status; }
        public String errorCode() { return errorCode; }
    }

    public record OptionView(String key, String title, String description, boolean recommended) {}
    public record ActivitySnippet(String id, String title, Instant start, Instant end, List<String> apps) {}
    public record QuestionView(String id, String category, String prompt, List<ActivitySnippet> activities, List<OptionView> options) {}
    public record AnswerView(String questionId, String optionKey, String label, String freeText) {}
    public record ProposalProjectGroup(String projectId, String projectName, boolean isNew, List<ActivitySnippet> activities) {}
    public record ProposalView(List<NewProjectSpec> newProjects, List<ProposalProjectGroup> projectGroups,
                               List<ActivitySnippet> dismissedActivities, List<AliasAddition> aliasAdditions,
                               List<String> newPreferences, int totalActivities) {}
    public record SessionView(String sessionId, int stepIndex, int totalQuestions, int pendingCount,
                              List<QuestionView> questions, List<AnswerView> answers, ProposalView proposal) {}

    private record InternalQuestion(String id, String category, String prompt, List<String> activityIds, List<OptionView> options) {}
    private record PreAssigned(String activityId, String projectId) {}
    private record PreparedProposal(ProposalView view, BatchPlan plan) {}

    private static final class Session {
        final String id;
        final Instant createdAt;
        Instant lastTouched;
        final Map<String, WorkspaceActivity> pendingById;
        final Map<String, WorkspaceProject> projectsById;
        final List<PreferenceRule> preferences;
        final List<InternalQuestion> questions;
        final List<PreAssigned> preAssigned;
        final List<AnswerView> answers = new ArrayList<>();
        PreparedProposal proposal;

        Session(String id, Instant now, Map<String, WorkspaceActivity> pendingById,
                Map<String, WorkspaceProject> projectsById, List<PreferenceRule> preferences,
                List<InternalQuestion> questions, List<PreAssigned> preAssigned) {
            this.id = id;
            this.createdAt = now;
            this.lastTouched = now;
            this.pendingById = pendingById;
            this.projectsById = projectsById;
            this.preferences = preferences;
            this.questions = questions;
            this.preAssigned = preAssigned;
        }
    }

    private final OntologyService ontology;
    private final LlmCompleter completer;
    private final Lang lang;
    private final Clock clock;
    private final LinkedHashMap<String, Session> sessions = new LinkedHashMap<>();

    public OntologyClarificationService(OntologyService ontology, LlmCompleter completer, Lang lang) {
        this(ontology, completer, lang, Clock.systemUTC());
    }

    public OntologyClarificationService(OntologyService ontology, LlmCompleter completer, Lang lang, Clock clock) {
        this.ontology = Objects.requireNonNull(ontology);
        this.completer = completer;
        this.lang = lang == null ? Lang.chinese() : lang;
        this.clock = Objects.requireNonNull(clock);
    }

    public boolean isLlmAvailable() {
        try {
            return completer != null && completer.available();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public SessionView start() {
        requireCompleterAvailable();
        WorkspaceView ws = ontology.workspace();
        List<WorkspaceActivity> pending = ws.activities().stream()
                .filter(a -> !a.dismissed() && !"confirmed".equals(a.status()))
                .limit(MAX_PENDING_ACTIVITIES)
                .toList();
        if (pending.isEmpty()) {
            return new SessionView(null, 0, 0, 0, List.of(), List.of(), null);
        }

        Map<String, WorkspaceActivity> pendingById = new LinkedHashMap<>();
        pending.forEach(a -> pendingById.put(a.id(), a));
        Map<String, WorkspaceProject> projectsById = new LinkedHashMap<>();
        ws.projects().forEach(p -> projectsById.put(p.id(), p));

        String basePrompt = buildStartPrompt(pending, ws.projects(), ws.preferences());
        StartParseResult parsed = callWithOneRetry(basePrompt, raw -> parseStartResponse(raw, pendingById.keySet(), projectsById.keySet()));

        Instant now = clock.instant();
        String sessionId = "clarify:" + UUID.randomUUID();
        Session session = new Session(sessionId, now, pendingById, projectsById, ws.preferences(),
                parsed.questions, parsed.preAssigned);
        synchronized (sessions) {
            evictExpiredLocked(now);
            while (sessions.size() >= MAX_SESSIONS) {
                String oldest = sessions.keySet().iterator().next();
                sessions.remove(oldest);
            }
            sessions.put(sessionId, session);
        }
        return toView(session);
    }

    public SessionView answer(String sessionId, String questionId, String optionKey, String freeText) {
        Session session = requireSession(sessionId);
        String qId = required(questionId, 64, "questionId");
        String optKey = optionKey == null ? "" : optionKey.strip();
        String free = freeText == null ? "" : bounded(freeText, 300, "freeText").strip();
        if (optKey.isEmpty() && free.isEmpty()) {
            throw new ClarificationException(400, "ontology.error.invalid", "Either optionKey or freeText is required");
        }

        int qIndex = -1;
        for (int i = 0; i < session.questions.size(); i++) {
            if (session.questions.get(i).id().equals(qId)) { qIndex = i; break; }
        }
        if (qIndex < 0) {
            throw new ClarificationException(400, "ontology.error.invalid", "Question not found");
        }

        InternalQuestion question = session.questions.get(qIndex);
        String label;
        if (!free.isEmpty()) {
            optKey = "";
            label = free;
        } else {
            String keyToFind = optKey;
            OptionView matched = question.options().stream().filter(o -> o.key().equals(keyToFind)).findFirst()
                    .orElseThrow(() -> new ClarificationException(400, "ontology.error.invalid", "Invalid optionKey"));
            label = matched.title();
        }

        synchronized (session) {
            if (qIndex > session.answers.size()) {
                throw new ClarificationException(400, "ontology.error.invalid", "Please answer earlier questions first");
            }
            while (session.answers.size() > qIndex) {
                session.answers.remove(session.answers.size() - 1);
            }
            session.proposal = null;
            session.answers.add(new AnswerView(qId, optKey, label, free));
            session.lastTouched = clock.instant();

            if (session.answers.size() < session.questions.size()) {
                return toView(session);
            }
        }

        // All questions answered: generate and validate structured proposal via LLM.
        requireCompleterAvailable();
        String proposalPrompt = buildProposalPrompt(session);
        PreparedProposal prepared = callWithOneRetry(proposalPrompt, raw -> parseProposalResponse(raw, session));
        synchronized (session) {
            session.proposal = prepared;
            session.lastTouched = clock.instant();
            return toView(session);
        }
    }

    public BatchResult apply(String sessionId) {
        Session session = requireSession(sessionId);
        PreparedProposal proposal;
        synchronized (session) {
            proposal = session.proposal;
        }
        if (proposal == null) {
            throw new ClarificationException(400, "ontology.error.invalid", "Clarification proposal is not ready");
        }
        BatchResult result = ontology.applyBatch(proposal.plan());
        synchronized (sessions) {
            sessions.remove(sessionId);
        }
        return result;
    }

    public void undo(String undoToken) {
        try {
            ontology.undoBatch(undoToken);
        } catch (UndoConflictException conflict) {
            throw new ClarificationException(409, "ontology.clarify.conflict", conflict.getMessage());
        } catch (IllegalArgumentException invalid) {
            throw new ClarificationException(400, "ontology.error.invalid", invalid.getMessage());
        }
    }

    private void requireCompleterAvailable() {
        if (completer == null) {
            throw new ClarificationException(503, "ontology.clarify.llmUnavailable", "LLM is not configured");
        }
        if (!completer.available()) {
            throw new ClarificationException(503, "ontology.clarify.llmUnavailable", "LLM is unavailable or budget exhausted");
        }
    }

    private Session requireSession(String sessionId) {
        String id = required(sessionId, 128, "sessionId");
        Instant now = clock.instant();
        synchronized (sessions) {
            evictExpiredLocked(now);
            Session session = sessions.get(id);
            if (session == null) {
                throw new ClarificationException(409, "ontology.clarify.conflict", "Clarification session expired or not found");
            }
            return session;
        }
    }

    private void evictExpiredLocked(Instant now) {
        sessions.entrySet().removeIf(e -> Duration.between(e.getValue().lastTouched, now).compareTo(SESSION_TTL) > 0);
    }

    @FunctionalInterface
    private interface Parser<T> {
        T parse(String raw) throws Exception;
    }

    private <T> T callWithOneRetry(String prompt, Parser<T> parser) {
        String currentPrompt = prompt;
        Exception lastError = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String raw;
            try {
                raw = completer.complete(currentPrompt, LLM_TIMEOUT);
            } catch (BudgetExceededException budget) {
                throw new ClarificationException(503, "ontology.clarify.budgetExceeded", "Model budget exhausted");
            } catch (LlmUnavailableException unavailable) {
                throw new ClarificationException(503, "ontology.clarify.llmUnavailable", "LLM unavailable");
            } catch (RuntimeException failure) {
                throw new ClarificationException(503, "ontology.clarify.llmUnavailable", "LLM request failed");
            }
            try {
                return parser.parse(raw);
            } catch (Exception parseError) {
                lastError = parseError;
                currentPrompt = prompt + "\n\nPrevious output failed validation (" + clip(parseError.getMessage(), 200)
                        + "). Return ONLY valid JSON matching the schema with valid IDs from the provided lists.";
            }
        }
        throw new ClarificationException(502, "ontology.clarify.invalidModelOutput",
                "Model returned invalid clarification structure" + (lastError == null ? "" : ": " + clip(lastError.getMessage(), 120)));
    }

    private record StartParseResult(List<InternalQuestion> questions, List<PreAssigned> preAssigned) {}

    private StartParseResult parseStartResponse(String raw, Set<String> validActivities, Set<String> validProjects) throws Exception {
        JsonNode root = JSON.readTree(stripFence(raw));
        if (!root.isObject()) throw new IllegalArgumentException("Expected JSON object");
        JsonNode qNodes = root.get("questions");
        if (qNodes == null || !qNodes.isArray() || qNodes.isEmpty()) {
            throw new IllegalArgumentException("questions array is required");
        }
        List<InternalQuestion> questions = new ArrayList<>();
        Set<String> seenQIds = new HashSet<>();
        for (int i = 0; i < Math.min(qNodes.size(), MAX_QUESTIONS); i++) {
            JsonNode q = qNodes.get(i);
            String id = q.path("id").asText("q" + (i + 1)).strip();
            if (id.isEmpty() || !seenQIds.add(id)) id = "q" + (i + 1);
            String category = clip(q.path("category").asText("").strip(), 80);
            String promptText = required(q.path("prompt").asText(""), 400, "question prompt");
            List<String> activityIds = new ArrayList<>();
            JsonNode actArr = q.get("activityIds");
            if (actArr != null && actArr.isArray()) {
                for (JsonNode a : actArr) {
                    String aid = a.asText("").strip();
                    if (validActivities.contains(aid) && !activityIds.contains(aid)) {
                        activityIds.add(aid);
                    }
                }
            }
            JsonNode optArr = q.get("options");
            if (optArr == null || !optArr.isArray() || optArr.size() < 2) {
                throw new IllegalArgumentException("Each question requires at least 2 options");
            }
            List<OptionView> options = new ArrayList<>();
            Set<String> seenOptKeys = new HashSet<>();
            for (int j = 0; j < Math.min(optArr.size(), 4); j++) {
                JsonNode o = optArr.get(j);
                String key = o.path("key").asText("opt" + (j + 1)).strip();
                if (key.isEmpty() || !seenOptKeys.add(key)) key = "opt" + (j + 1);
                String title = required(o.path("title").asText(""), 140, "option title");
                String desc = clip(o.path("description").asText("").strip(), 240);
                boolean rec = o.path("recommended").asBoolean(j == 0);
                options.add(new OptionView(key, title, desc, rec));
            }
            questions.add(new InternalQuestion(id, category, promptText, List.copyOf(activityIds), List.copyOf(options)));
        }

        List<PreAssigned> preAssigned = new ArrayList<>();
        JsonNode preArr = root.get("preAssigned");
        if (preArr != null && preArr.isArray()) {
            for (JsonNode p : preArr) {
                String aid = p.path("activityId").asText("").strip();
                String pid = p.path("projectId").asText("").strip();
                if (validActivities.contains(aid) && validProjects.contains(pid)) {
                    preAssigned.add(new PreAssigned(aid, pid));
                }
            }
        }
        return new StartParseResult(List.copyOf(questions), List.copyOf(preAssigned));
    }

    private PreparedProposal parseProposalResponse(String raw, Session session) throws Exception {
        JsonNode root = JSON.readTree(stripFence(raw));
        if (!root.isObject()) throw new IllegalArgumentException("Expected JSON object");

        List<NewProjectSpec> newProjects = new ArrayList<>();
        Map<String, NewProjectSpec> newProjectByKey = new LinkedHashMap<>();
        JsonNode npArr = root.get("newProjects");
        if (npArr != null && npArr.isArray()) {
            for (int i = 0; i < Math.min(npArr.size(), 10); i++) {
                JsonNode np = npArr.get(i);
                String key = np.path("clientKey").asText("new:" + (i + 1)).strip();
                String name = required(np.path("name").asText(""), 200, "new project name");
                String desc = clip(np.path("description").asText("").strip(), 500);
                List<String> aliases = new ArrayList<>();
                JsonNode al = np.get("aliases");
                if (al != null && al.isArray()) {
                    for (JsonNode a : al) {
                        String val = a.asText("").strip();
                        if (!val.isEmpty() && aliases.size() < 15) aliases.add(clip(val, 100));
                    }
                }
                NewProjectSpec spec = new NewProjectSpec(key, name, desc, aliases);
                newProjects.add(spec);
                newProjectByKey.put(key, spec);
            }
        }

        Set<String> validProjects = new HashSet<>(session.projectsById.keySet());
        validProjects.addAll(newProjectByKey.keySet());

        Map<String, String> assignedByActivity = new LinkedHashMap<>();
        JsonNode assignArr = root.get("assignments");
        if (assignArr != null && assignArr.isArray()) {
            for (JsonNode item : assignArr) {
                String aid = item.path("activityId").asText("").strip();
                String pid = item.path("projectId").asText("").strip();
                if (!session.pendingById.containsKey(aid)) {
                    throw new IllegalArgumentException("Unknown activityId: " + aid);
                }
                if (!validProjects.contains(pid)) {
                    throw new IllegalArgumentException("Unknown projectId: " + pid);
                }
                assignedByActivity.put(aid, pid);
            }
        }

        Set<String> dismissedIds = new LinkedHashSet<>();
        JsonNode disArr = root.get("dismissedActivityIds");
        if (disArr != null && disArr.isArray()) {
            for (JsonNode d : disArr) {
                String aid = d.asText("").strip();
                if (!session.pendingById.containsKey(aid)) {
                    throw new IllegalArgumentException("Unknown dismissed activityId: " + aid);
                }
                if (!assignedByActivity.containsKey(aid)) {
                    dismissedIds.add(aid);
                }
            }
        }

        List<AliasAddition> aliasAdditions = new ArrayList<>();
        JsonNode aliasArr = root.get("aliasAdditions");
        if (aliasArr != null && aliasArr.isArray()) {
            for (JsonNode a : aliasArr) {
                String pid = a.path("projectId").asText("").strip();
                String alias = a.path("alias").asText("").strip();
                if (validProjects.contains(pid) && !alias.isEmpty() && aliasAdditions.size() < 40) {
                    aliasAdditions.add(new AliasAddition(pid, clip(alias, 100)));
                }
            }
        }

        List<String> newPreferences = new ArrayList<>();
        JsonNode prefArr = root.get("newPreferences");
        if (prefArr != null && prefArr.isArray()) {
            for (JsonNode p : prefArr) {
                String rule = p.asText("").strip();
                if (!rule.isEmpty() && newPreferences.size() < 10) {
                    newPreferences.add(clip(rule, 200));
                }
            }
        }

        // Build BatchPlan
        List<ActivityDecision> decisions = new ArrayList<>();
        Map<String, List<ActivitySnippet>> grouped = new LinkedHashMap<>();
        for (var entry : assignedByActivity.entrySet()) {
            decisions.add(new ActivityDecision(entry.getKey(), "assign", entry.getValue()));
            grouped.computeIfAbsent(entry.getValue(), k -> new ArrayList<>())
                    .add(toSnippet(session.pendingById.get(entry.getKey())));
        }
        List<ActivitySnippet> dismissedSnippets = new ArrayList<>();
        for (String aid : dismissedIds) {
            decisions.add(new ActivityDecision(aid, "dismiss", ""));
            dismissedSnippets.add(toSnippet(session.pendingById.get(aid)));
        }

        List<ProposalProjectGroup> groups = new ArrayList<>();
        for (var entry : grouped.entrySet()) {
            String pid = entry.getKey();
            boolean isNew = newProjectByKey.containsKey(pid);
            String name = isNew ? newProjectByKey.get(pid).name() : session.projectsById.get(pid).name();
            groups.add(new ProposalProjectGroup(pid, name, isNew, List.copyOf(entry.getValue())));
        }

        BatchPlan plan = new BatchPlan(newProjects, aliasAdditions, decisions, newPreferences);
        ProposalView view = new ProposalView(List.copyOf(newProjects), List.copyOf(groups),
                List.copyOf(dismissedSnippets), List.copyOf(aliasAdditions),
                List.copyOf(newPreferences), assignedByActivity.size() + dismissedIds.size());
        return new PreparedProposal(view, plan);
    }

    private SessionView toView(Session session) {
        List<QuestionView> qViews = session.questions.stream().map(q -> new QuestionView(
                q.id(), q.category(), q.prompt(),
                q.activityIds().stream().map(session.pendingById::get).filter(Objects::nonNull).map(this::toSnippet).toList(),
                q.options())).toList();
        return new SessionView(session.id, session.answers.size(), session.questions.size(),
                session.pendingById.size(), qViews, List.copyOf(session.answers),
                session.proposal == null ? null : session.proposal.view());
    }

    private ActivitySnippet toSnippet(WorkspaceActivity a) {
        return new ActivitySnippet(a.id(), a.title(), a.start(), a.end(), a.apps());
    }

    private String buildStartPrompt(List<WorkspaceActivity> pending, List<WorkspaceProject> projects, List<PreferenceRule> preferences) {
        StringBuilder sb = new StringBuilder();
        boolean zh = lang.code().startsWith("zh");
        sb.append(zh
                ? "你是个人工作项目整理助手。请将下面的待整理活动聚合并压缩为 1 到 4 个高杠杆澄清问题，使用户只需点选少量问题即可完成归类。严禁编造不存在的 activityId 或 projectId，不要声称任务已完成。\n"
                : "You are a personal work-project organizer. Cluster the pending activities below into 1 to 4 high-leverage clarification questions so the user can organize everything in a few clicks. Never invent activityId or projectId, and never claim task completion.\n");
        sb.append("\nExisting projects (JSON):\n").append(toJson(projects.stream().map(p -> Map.of(
                "id", p.id(), "name", p.name(), "aliases", p.aliases())).toList()));
        sb.append("\n\nPersisted user preference rules:\n").append(formatPreferences(preferences));
        sb.append("\n\nPending activities (JSON):\n").append(toJson(pending.stream().map(a -> Map.of(
                "id", a.id(), "title", clip(a.title(), 160), "summary", clip(a.description(), 200),
                "apps", a.apps(), "status", a.status(),
                "currentProjectId", Objects.toString(a.projectId(), ""),
                "candidateProjectIds", a.candidateProjectIds())).toList()));
        sb.append("\n\nReturn ONLY a JSON object with schema:\n")
                .append("{\"questions\":[{\"id\":\"q1\",\"category\":\"short label\",\"prompt\":\"clear question\",\"activityIds\":[\"...\"],")
                .append("\"options\":[{\"key\":\"opt1\",\"title\":\"short option\",\"description\":\"effect\",\"recommended\":true},{\"key\":\"opt2\",\"title\":\"...\",\"description\":\"...\",\"recommended\":false}]}],")
                .append("\"preAssigned\":[{\"activityId\":\"...\",\"projectId\":\"...\"}]}");
        return sb.toString();
    }

    private String buildProposalPrompt(Session session) {
        StringBuilder sb = new StringBuilder();
        boolean zh = lang.code().startsWith("zh");
        sb.append(zh
                ? "根据用户的澄清回答，生成最终的结构化整理草案 JSON。所有 activityId 必须来自待整理列表，所有 projectId 必须来自已有项目或你在 newProjects 中声明的 clientKey。不得编造 ID，不得声称任务已完成。\n"
                : "Generate the final structured organization proposal JSON based on the user's clarification answers. Every activityId must come from the pending list and every projectId must be an existing project id or a clientKey declared in newProjects. Never invent IDs or claim task completion.\n");
        sb.append("\nExisting projects:\n").append(toJson(session.projectsById.values().stream().map(p -> Map.of(
                "id", p.id(), "name", p.name(), "aliases", p.aliases())).toList()));
        sb.append("\n\nPersisted user preference rules:\n").append(formatPreferences(session.preferences));
        sb.append("\n\nPending activities:\n").append(toJson(session.pendingById.values().stream().map(a -> Map.of(
                "id", a.id(), "title", clip(a.title(), 160), "apps", a.apps(), "status", a.status())).toList()));
        sb.append("\n\nQuestions & user answers:\n").append(toJson(buildQaPairs(session)));
        sb.append("\n\nReturn ONLY a JSON object with schema:\n")
                .append("{\"newProjects\":[{\"clientKey\":\"new:1\",\"name\":\"...\",\"description\":\"...\",\"aliases\":[\"...\"]}],")
                .append("\"assignments\":[{\"activityId\":\"...\",\"projectId\":\"...\"}],")
                .append("\"dismissedActivityIds\":[\"...\"],")
                .append("\"aliasAdditions\":[{\"projectId\":\"...\",\"alias\":\"...\"}],")
                .append("\"newPreferences\":[\"concise reusable preference rule\"]}");
        return sb.toString();
    }

    private List<Map<String, Object>> buildQaPairs(Session session) {
        List<Map<String, Object>> pairs = new ArrayList<>();
        for (int i = 0; i < session.questions.size(); i++) {
            InternalQuestion q = session.questions.get(i);
            AnswerView a = i < session.answers.size() ? session.answers.get(i) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("questionId", q.id());
            row.put("prompt", q.prompt());
            row.put("activityIds", q.activityIds());
            if (a != null) {
                row.put("selectedOptionKey", a.optionKey());
                row.put("selectedLabel", a.label());
                row.put("freeText", a.freeText());
            }
            pairs.add(row);
        }
        return pairs;
    }

    private String formatPreferences(List<PreferenceRule> preferences) {
        if (preferences == null || preferences.isEmpty()) return "(none)";
        StringBuilder sb = new StringBuilder();
        for (PreferenceRule p : preferences) {
            String line = "- " + p.rule() + "\n";
            if (sb.length() + line.length() > MAX_PREFERENCE_CHARS) break;
            sb.append(line);
        }
        return sb.toString();
    }

    private static String toJson(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("Failed to serialize prompt", e); }
    }

    private static String stripFence(String raw) {
        if (raw == null) throw new IllegalArgumentException("Empty model response");
        String trimmed = raw.strip();
        if (trimmed.startsWith("```")) {
            int firstNewline = trimmed.indexOf('\n');
            int lastFence = trimmed.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return trimmed.substring(firstNewline + 1, lastFence).strip();
            }
        }
        return trimmed;
    }
}
