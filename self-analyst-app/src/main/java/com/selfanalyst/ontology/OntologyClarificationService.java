package com.selfanalyst.ontology;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.selfanalyst.agent.SelfAnalystAgent;
import com.selfanalyst.i18n.Lang;
import com.selfanalyst.wiki.WikiSummaryPipeline;
import com.selfanalyst.wiki.usage.BudgetExceededException;
import com.selfanalyst.wiki.usage.LlmUnavailableException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static com.selfanalyst.ontology.Ontology.*;

/**
 * Orchestrates bounded, privacy-safe conversational clarification sessions over PlainTask.
 * Pending activities are deterministically pre-clustered before calling the model and fanned out
 * to all matching historical records when building proposals; all mutations require explicit user confirmation.
 */
public final class OntologyClarificationService {
    private static final Logger log = LoggerFactory.getLogger(OntologyClarificationService.class);
    private static final int MAX_SESSIONS = 8;
    private static final int MAX_CLUSTERS = 30;
    private static final int MAX_PREVIEW_SAMPLES = 12;
    private static final int MAX_CLUSTER_APPS = 4;
    private static final int MAX_SNIPPET_DESCRIPTION_CHARS = 500;
    private static final int MAX_SNIPPET_EVIDENCE = 5;
    private static final int MAX_SNIPPET_EVIDENCE_CHARS = 160;
    private static final int MAX_FOLLOWUP_SUMMARY_CHARS = 300;
    private static final int MAX_FOLLOWUP_EVIDENCE = 4;
    private static final int MAX_FOLLOWUP_EVIDENCE_CHARS = 120;
    private static final int MAX_PROMPT_PROJECTS = 30;
    private static final int MAX_PROMPT_MEMORY_PROJECTS = 20;
    private static final int MAX_MEMORY_PROJECT_NAME_CHARS = 60;
    private static final int MAX_PROMPT_ALIASES = 8;
    private static final int MAX_PROJECT_SAMPLE_ACTIVITIES = 3;
    private static final int MAX_FOLLOWUPS_PER_QUESTION = 6;
    private static final int MAX_QUESTIONS = 4;
    private static final int MAX_PREFERENCE_CHARS = 3000;
    private static final Duration SESSION_TTL = Duration.ofMinutes(30);
    private static final Duration LLM_TIMEOUT = Duration.ofSeconds(120);
    private static final Pattern PAREN_GROUP = Pattern.compile("\\s*[（(]([^()（）]{1,220})[)）]");
    private static final Pattern CODE_SEPARATOR = Pattern.compile("[\\s,，、;；/&~\\-—–至到和与及等]+|\\band\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NEW_KEY_TOKEN = Pattern.compile("new:\\d+", Pattern.CASE_INSENSITIVE);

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
    public record ActivitySnippet(String id, String title, String description, Instant start, Instant end,
                                  List<String> apps, List<String> evidence) {
        public ActivitySnippet {
            description = description == null ? "" : clip(description.strip(), MAX_SNIPPET_DESCRIPTION_CHARS);
            apps = apps == null ? List.of() : List.copyOf(apps);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
        public ActivitySnippet(String id, String title, Instant start, Instant end, List<String> apps) {
            this(id, title, "", start, end, apps, List.of());
        }
    }
    public record FollowUpView(String userText, String assistantReply) {}
    public record QuestionView(String id, String category, String inferredProject, String prompt,
                               List<ActivitySnippet> activities, int totalActivityCount,
                               List<OptionView> options, List<FollowUpView> followUps) {
        public QuestionView(String id, String category, String inferredProject, String prompt,
                            List<ActivitySnippet> activities, List<OptionView> options,
                            List<FollowUpView> followUps) {
            this(id, category, inferredProject, prompt, activities,
                    activities == null ? 0 : activities.size(), options, followUps);
        }
    }
    public record AnswerView(String questionId, String optionKey, String label, String freeText) {}
    public record ProposalProjectGroup(String projectId, String projectName, boolean isNew,
                                       List<ActivitySnippet> activities, int totalCount, int aliasMatchedCount) {
        public ProposalProjectGroup(String projectId, String projectName, boolean isNew,
                                    List<ActivitySnippet> activities) {
            this(projectId, projectName, isNew, activities,
                    activities == null ? 0 : activities.size(), 0);
        }
    }
    public record ProposalView(List<NewProjectSpec> newProjects, List<ProposalProjectGroup> projectGroups,
                               List<ActivitySnippet> dismissedActivities, List<ActivitySnippet> deferredActivities,
                               List<AliasAddition> aliasAdditions, List<String> newPreferences,
                               int totalActivities, int dismissedCount, int deferredCount,
                               int aliasMatchedCount, List<String> matchedRules) {
        public ProposalView(List<NewProjectSpec> newProjects, List<ProposalProjectGroup> projectGroups,
                            List<ActivitySnippet> dismissedActivities, List<AliasAddition> aliasAdditions,
                            List<String> newPreferences, int totalActivities) {
            this(newProjects, projectGroups, dismissedActivities, List.of(), aliasAdditions, newPreferences,
                    totalActivities, dismissedActivities == null ? 0 : dismissedActivities.size(), 0, 0, List.of());
        }
    }
    public record SessionView(String sessionId, int stepIndex, int totalQuestions, int pendingCount,
                              List<QuestionView> questions, List<AnswerView> answers, ProposalView proposal) {}

    private record ActivityCluster(
            String key,
            String representativeTitle,
            String sampleSummary,
            Instant earliestStart,
            Instant latestStart,
            List<String> apps,
            String status,
            String inferredProjectId,
            List<String> candidateProjectIds,
            List<String> memberIds) {}

    private record InternalQuestion(String id, String category, String inferredProject, String prompt,
                                    List<String> activityIds, List<OptionView> options) {}
    private record PreAssigned(List<String> activityIds, String projectId) {}
    private record PreparedProposal(ProposalView view, BatchPlan plan) {}
    private record FreeTextDecision(String intent, String reply, String answerSummary) {}

    private record IdIndex(
            Map<String, List<String>> clusterAliasToIds,
            Map<String, String> projectAliasToId,
            Map<String, String> projectIdToAlias) {
        static IdIndex create(List<ActivityCluster> clusters, List<WorkspaceProject> promptProjects) {
            Map<String, List<String>> cAliasToIds = new LinkedHashMap<>();
            for (int i = 0; i < clusters.size(); i++) {
                ActivityCluster cluster = clusters.get(i);
                cAliasToIds.put("C" + (i + 1), cluster.memberIds());
            }
            Map<String, String> pAliasToId = new LinkedHashMap<>();
            Map<String, String> pIdToAlias = new LinkedHashMap<>();
            for (int i = 0; i < promptProjects.size(); i++) {
                String alias = "P" + (i + 1);
                String realId = promptProjects.get(i).id();
                pAliasToId.put(alias, realId);
                pIdToAlias.put(realId, alias);
            }
            return new IdIndex(Map.copyOf(cAliasToIds), Map.copyOf(pAliasToId), Map.copyOf(pIdToAlias));
        }

        List<String> resolveActivities(String rawId, Set<String> validRealIds) {
            if (rawId == null || rawId.isEmpty()) return List.of();
            if (validRealIds.contains(rawId)) return List.of(rawId);
            List<String> mapped = clusterAliasToIds.get(rawId);
            if (mapped != null) {
                return mapped.stream().filter(validRealIds::contains).toList();
            }
            return List.of();
        }

        String resolveProject(String rawId, Set<String> newProjectKeys, Set<String> validRealIds) {
            if (rawId == null || rawId.isEmpty()) return null;
            if (newProjectKeys.contains(rawId) || validRealIds.contains(rawId)) return rawId;
            String mapped = projectAliasToId.get(rawId);
            return mapped != null && validRealIds.contains(mapped) ? mapped : null;
        }
    }

    private static final class Session {
        final String id;
        final Instant createdAt;
        Instant lastTouched;
        final Map<String, WorkspaceActivity> allPendingById;
        final List<ActivityCluster> clusters;
        final Map<String, List<String>> clusterAliasByFirstId;
        final Map<String, WorkspaceProject> projectsById;
        final List<WorkspaceProject> promptProjects;
        final Map<String, List<String>> projectSampleActivities;
        final IdIndex idIndex;
        final List<PreferenceRule> preferences;
        final List<InternalQuestion> questions;
        final List<PreAssigned> preAssigned;
        final Map<String, List<FollowUpView>> followUpsByQuestion = new LinkedHashMap<>();
        final List<AnswerView> answers = new ArrayList<>();
        PreparedProposal proposal;

        Session(String id, Instant now, Map<String, WorkspaceActivity> allPendingById,
                List<ActivityCluster> clusters, Map<String, WorkspaceProject> projectsById,
                List<WorkspaceProject> promptProjects, Map<String, List<String>> projectSampleActivities,
                IdIndex idIndex, List<PreferenceRule> preferences, List<InternalQuestion> questions,
                List<PreAssigned> preAssigned) {
            this.id = id;
            this.createdAt = now;
            this.lastTouched = now;
            this.allPendingById = allPendingById;
            this.clusters = clusters;
            Map<String, List<String>> reverse = new HashMap<>();
            idIndex.clusterAliasToIds().forEach((alias, ids) -> {
                for (String mid : ids) {
                    reverse.computeIfAbsent(mid, k -> new ArrayList<>()).add(alias);
                }
            });
            this.clusterAliasByFirstId = reverse;
            this.projectsById = projectsById;
            this.promptProjects = promptProjects;
            this.projectSampleActivities = projectSampleActivities;
            this.idIndex = idIndex;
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
        List<WorkspaceActivity> allPending = ws.activities().stream()
                .filter(a -> !a.dismissed() && !a.deferred() && !"confirmed".equals(a.status()))
                .toList();
        if (allPending.isEmpty()) {
            return new SessionView(null, 0, 0, 0, List.of(), List.of(), null);
        }

        Map<String, WorkspaceActivity> allPendingById = new LinkedHashMap<>();
        allPending.forEach(a -> allPendingById.put(a.id(), a));
        List<ActivityCluster> clusters = clusterPendingActivities(allPending);
        Map<String, WorkspaceProject> projectsById = new LinkedHashMap<>();
        ws.projects().forEach(p -> projectsById.put(p.id(), p));
        List<WorkspaceProject> promptProjects = selectPromptProjects(ws.projects());
        Map<String, List<String>> projectSamples = collectProjectSampleActivities(ws.activities());
        IdIndex idIndex = IdIndex.create(clusters, promptProjects);

        String basePrompt = buildStartPrompt(clusters, promptProjects, projectSamples, idIndex, ws.preferences());
        StartParseResult parsed = callWithOneRetry("start", basePrompt,
                raw -> parseStartResponse(raw, allPendingById.keySet(), projectsById, idIndex));

        Instant now = clock.instant();
        String sessionId = "clarify:" + UUID.randomUUID();
        Session session = new Session(sessionId, now, allPendingById, clusters, projectsById, promptProjects,
                projectSamples, idIndex, ws.preferences(), parsed.questions, parsed.preAssigned);
        registerSession(sessionId, session, now);
        return toView(session);
    }

    /** Manually previews batch application of saved natural-language preference rules without mutating local data. */
    public SessionView applyPreferences() {
        requireCompleterAvailable();
        WorkspaceView ws = ontology.workspace();
        List<PreferenceRule> preferences = ws.preferences();
        if (preferences == null || preferences.isEmpty()) {
            throw new ClarificationException(400, "ontology.clarify.noPreferences", "No saved preference rules");
        }
        List<WorkspaceActivity> allPending = ws.activities().stream()
                .filter(a -> !a.dismissed() && !a.deferred() && !"confirmed".equals(a.status()))
                .toList();
        if (allPending.isEmpty()) {
            return new SessionView(null, 0, 0, 0, List.of(), List.of(), null);
        }

        Map<String, WorkspaceActivity> allPendingById = new LinkedHashMap<>();
        allPending.forEach(a -> allPendingById.put(a.id(), a));
        List<ActivityCluster> clusters = clusterPendingActivities(allPending);
        Map<String, WorkspaceProject> projectsById = new LinkedHashMap<>();
        ws.projects().forEach(p -> projectsById.put(p.id(), p));
        List<WorkspaceProject> promptProjects = selectPromptProjects(ws.projects());
        Map<String, List<String>> projectSamples = collectProjectSampleActivities(ws.activities());
        IdIndex idIndex = IdIndex.create(clusters, promptProjects);

        Instant now = clock.instant();
        String sessionId = "rules:" + UUID.randomUUID();
        Session session = new Session(sessionId, now, allPendingById, clusters, projectsById, promptProjects,
                projectSamples, idIndex, preferences, List.of(), List.of());

        String prompt = buildApplyRulesPrompt(session);
        PreparedProposal prepared = callWithOneRetry("apply-rules", prompt,
                raw -> parseProposalResponse(raw, session, false));

        if (prepared.view().totalActivities() == 0) {
            return new SessionView(null, 0, 0, allPending.size(), List.of(), List.of(), prepared.view());
        }
        session.proposal = prepared;
        registerSession(sessionId, session, now);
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
            String freeTextPrompt;
            synchronized (session) {
                if (qIndex > session.answers.size()) {
                    throw new ClarificationException(400, "ontology.error.invalid", "Please answer earlier questions first");
                }
                freeTextPrompt = buildFreeTextPrompt(session, question, free);
            }
            requireCompleterAvailable();
            FreeTextDecision decision = callWithOneRetry("reply", freeTextPrompt,
                    raw -> parseFreeTextResponse(raw, session));
            if ("followup".equals(decision.intent())) {
                synchronized (session) {
                    if (qIndex > session.answers.size()) {
                        throw new ClarificationException(400, "ontology.error.invalid", "Please answer earlier questions first");
                    }
                    List<FollowUpView> thread = session.followUpsByQuestion.computeIfAbsent(qId, k -> new ArrayList<>());
                    while (thread.size() >= MAX_FOLLOWUPS_PER_QUESTION) {
                        thread.remove(0);
                    }
                    thread.add(new FollowUpView(free, decision.reply()));
                    session.lastTouched = clock.instant();
                    return toView(session);
                }
            }
            optKey = "";
            label = decision.answerSummary().isEmpty() ? free : decision.answerSummary();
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
        String proposalPrompt;
        synchronized (session) {
            proposalPrompt = buildProposalPrompt(session);
        }
        PreparedProposal prepared = callWithOneRetry("proposal", proposalPrompt,
                raw -> parseProposalResponse(raw, session, true));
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

    private void registerSession(String sessionId, Session session, Instant now) {
        synchronized (sessions) {
            evictExpiredLocked(now);
            while (sessions.size() >= MAX_SESSIONS) {
                String oldest = sessions.keySet().iterator().next();
                sessions.remove(oldest);
            }
            sessions.put(sessionId, session);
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

    /** Deterministically clusters pending activities by normalized title and inferred project id. */
    private static List<ActivityCluster> clusterPendingActivities(List<WorkspaceActivity> allPending) {
        Map<String, List<WorkspaceActivity>> buckets = new LinkedHashMap<>();
        for (WorkspaceActivity a : allPending) {
            String normTitle = normalize(a.title());
            String inferredPid = ("inferred".equals(a.status()) && a.projectId() != null) ? a.projectId() : "";
            String key = normTitle + "\n" + inferredPid;
            buckets.computeIfAbsent(key, k -> new ArrayList<>()).add(a);
        }
        List<ActivityCluster> clusters = new ArrayList<>(buckets.size());
        for (var entry : buckets.entrySet()) {
            List<WorkspaceActivity> members = entry.getValue();
            WorkspaceActivity rep = members.getFirst();
            Instant earliest = null;
            Instant latest = null;
            Map<String, Integer> appCounts = new LinkedHashMap<>();
            String summary = "";
            Set<String> candidates = new LinkedHashSet<>();
            List<String> memberIds = new ArrayList<>(members.size());
            for (WorkspaceActivity m : members) {
                memberIds.add(m.id());
                if (m.start() != null) {
                    if (earliest == null || m.start().isBefore(earliest)) earliest = m.start();
                    if (latest == null || m.start().isAfter(latest)) latest = m.start();
                }
                if (m.apps() != null) {
                    for (String app : m.apps()) {
                        if (app != null && !app.isBlank()) appCounts.merge(app, 1, Integer::sum);
                    }
                }
                if (summary.isEmpty() && m.description() != null && !m.description().isBlank()) {
                    summary = clip(m.description(), 100);
                }
                if (m.candidateProjectIds() != null) candidates.addAll(m.candidateProjectIds());
            }
            List<String> topApps = appCounts.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .limit(MAX_CLUSTER_APPS)
                    .map(Map.Entry::getKey)
                    .toList();
            String inferredPid = ("inferred".equals(rep.status()) && rep.projectId() != null) ? rep.projectId() : null;
            clusters.add(new ActivityCluster(
                    entry.getKey(),
                    clip(rep.title(), 120),
                    summary,
                    earliest,
                    latest,
                    topApps,
                    rep.status(),
                    inferredPid,
                    List.copyOf(candidates),
                    List.copyOf(memberIds)));
        }
        clusters.sort(Comparator
                .comparingInt((ActivityCluster c) -> c.memberIds().size()).reversed()
                .thenComparing(ActivityCluster::latestStart, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(ActivityCluster::representativeTitle));
        return clusters.stream().limit(MAX_CLUSTERS).toList();
    }

    private static List<WorkspaceProject> selectPromptProjects(List<WorkspaceProject> allProjects) {
        if (allProjects == null || allProjects.isEmpty()) return List.of();
        List<WorkspaceProject> selected = new ArrayList<>();
        for (WorkspaceProject p : allProjects) {
            if ("manual".equals(p.source()) && selected.size() < MAX_PROMPT_PROJECTS) {
                selected.add(p);
            }
        }
        int memoryAdded = 0;
        for (WorkspaceProject p : allProjects) {
            if (selected.size() >= MAX_PROMPT_PROJECTS) break;
            if ("manual".equals(p.source())) continue;
            if ("memory".equals(p.source())) {
                if (memoryAdded >= MAX_PROMPT_MEMORY_PROJECTS) continue;
                if (p.name() == null || p.name().codePointCount(0, p.name().length()) > MAX_MEMORY_PROJECT_NAME_CHARS) continue;
                memoryAdded++;
            }
            selected.add(p);
        }
        return List.copyOf(selected);
    }

    private static Map<String, List<String>> collectProjectSampleActivities(List<WorkspaceActivity> activities) {
        if (activities == null || activities.isEmpty()) return Map.of();
        Map<String, List<String>> samples = new LinkedHashMap<>();
        for (WorkspaceActivity a : activities) {
            if (a.dismissed() || a.deferred() || a.projectId() == null || a.projectId().isBlank()) continue;
            List<String> titles = samples.computeIfAbsent(a.projectId(), k -> new ArrayList<>());
            if (titles.size() >= MAX_PROJECT_SAMPLE_ACTIVITIES) continue;
            String title = clip(a.title(), 120);
            if (!title.isBlank() && !titles.contains(title)) {
                titles.add(title);
            }
        }
        Map<String, List<String>> immutable = new LinkedHashMap<>();
        samples.forEach((k, v) -> immutable.put(k, List.copyOf(v)));
        return Map.copyOf(immutable);
    }

    @FunctionalInterface
    private interface Parser<T> {
        T parse(String raw) throws Exception;
    }

    private <T> T callWithOneRetry(String stage, String prompt, Parser<T> parser) {
        String currentPrompt = prompt;
        Exception lastError = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            String raw;
            try {
                raw = completer.complete(currentPrompt, LLM_TIMEOUT);
            } catch (BudgetExceededException budget) {
                log.warn("Ontology clarification blocked by budget: stage={}", stage);
                throw new ClarificationException(503, "ontology.clarify.budgetExceeded", "Model budget exhausted");
            } catch (LlmUnavailableException unavailable) {
                log.warn("Ontology clarification model unavailable: stage={}", stage);
                throw new ClarificationException(503, "ontology.clarify.llmUnavailable", "LLM unavailable");
            } catch (WikiSummaryPipeline.CallFailure failure) {
                log.warn("Ontology clarification call failed: stage={}, kind={}, code={}", stage, failure.kind(), failure.code());
                throw mapCallFailure(failure);
            } catch (RuntimeException failure) {
                log.warn("Ontology clarification request failed: stage={}, error={}", stage, failure.getClass().getSimpleName());
                throw new ClarificationException(503, "ontology.clarify.requestFailed", "LLM request failed");
            }
            try {
                return parser.parse(raw);
            } catch (Exception parseError) {
                lastError = parseError;
                log.warn("Ontology clarification returned invalid structure: stage={}, attempt={}, error={}",
                        stage, attempt + 1, parseError.getClass().getSimpleName());
                currentPrompt = prompt + "\n\nPrevious output failed validation (" + clip(parseError.getMessage(), 200)
                        + "). Return ONLY valid JSON matching the schema with valid IDs from the provided lists.";
            }
        }
        throw new ClarificationException(502, "ontology.clarify.invalidModelOutput",
                "Model returned invalid clarification structure" + (lastError == null ? "" : ": " + clip(lastError.getMessage(), 120)));
    }

    private static ClarificationException mapCallFailure(WikiSummaryPipeline.CallFailure failure) {
        return switch (failure.kind()) {
            case GLOBAL_BUDGET, PERIOD_BUDGET ->
                    new ClarificationException(503, "ontology.clarify.budgetExceeded", "Model budget exhausted");
            case TIMEOUT ->
                    new ClarificationException(504, "ontology.clarify.timeout", "LLM request timed out");
            default ->
                    new ClarificationException(503, "ontology.clarify.requestFailed", "LLM request failed");
        };
    }

    private record StartParseResult(List<InternalQuestion> questions, List<PreAssigned> preAssigned) {}

    private StartParseResult parseStartResponse(String raw, Set<String> validActivities,
                                                Map<String, WorkspaceProject> projectsById, IdIndex idIndex) throws Exception {
        JsonNode root = JSON.readTree(stripFence(raw));
        if (!root.isObject()) throw new IllegalArgumentException("Expected JSON object");
        JsonNode qNodes = root.get("questions");
        if (qNodes == null || !qNodes.isArray() || qNodes.isEmpty()) {
            throw new IllegalArgumentException("questions array is required");
        }
        Set<String> validProjects = projectsById.keySet();
        List<InternalQuestion> questions = new ArrayList<>();
        Set<String> seenQIds = new HashSet<>();
        for (int i = 0; i < Math.min(qNodes.size(), MAX_QUESTIONS); i++) {
            JsonNode q = qNodes.get(i);
            String id = q.path("id").asText("q" + (i + 1)).strip();
            if (id.isEmpty() || !seenQIds.add(id)) id = "q" + (i + 1);
            String category = clip(sanitizeDisplayText(q.path("category").asText("").strip(), idIndex, projectsById), 80);
            String inferredProject = clip(sanitizeDisplayText(q.path("inferredProject").asText("").strip(), idIndex, projectsById), 80);
            String rawPromptText = required(q.path("prompt").asText(""), 400, "question prompt");
            String cleanedPrompt = sanitizeDisplayText(rawPromptText, idIndex, projectsById);
            String promptText = required(cleanedPrompt.isEmpty() ? rawPromptText : cleanedPrompt, 400, "question prompt");
            LinkedHashSet<String> activityIds = new LinkedHashSet<>();
            JsonNode actArr = q.get("activityIds");
            if (actArr != null && actArr.isArray()) {
                for (JsonNode a : actArr) {
                    activityIds.addAll(idIndex.resolveActivities(a.asText("").strip(), validActivities));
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
                String rawTitle = required(o.path("title").asText(""), 140, "option title");
                String cleanedTitle = sanitizeDisplayText(rawTitle, idIndex, projectsById);
                String title = required(cleanedTitle.isEmpty() ? rawTitle : cleanedTitle, 140, "option title");
                String desc = clip(sanitizeDisplayText(o.path("description").asText("").strip(), idIndex, projectsById), 240);
                boolean rec = o.path("recommended").asBoolean(j == 0);
                options.add(new OptionView(key, title, desc, rec));
            }
            questions.add(new InternalQuestion(id, category, inferredProject, promptText, List.copyOf(activityIds), List.copyOf(options)));
        }

        List<PreAssigned> preAssigned = new ArrayList<>();
        JsonNode preArr = root.get("preAssigned");
        if (preArr != null && preArr.isArray()) {
            for (JsonNode p : preArr) {
                List<String> aids = idIndex.resolveActivities(p.path("activityId").asText("").strip(), validActivities);
                String pid = idIndex.resolveProject(p.path("projectId").asText("").strip(), Set.of(), validProjects);
                if (!aids.isEmpty() && pid != null) {
                    preAssigned.add(new PreAssigned(aids, pid));
                }
            }
        }
        return new StartParseResult(List.copyOf(questions), List.copyOf(preAssigned));
    }

    private FreeTextDecision parseFreeTextResponse(String raw, Session session) throws Exception {
        JsonNode root = JSON.readTree(stripFence(raw));
        if (!root.isObject()) throw new IllegalArgumentException("Expected JSON object");
        String intent = root.path("intent").asText("").strip().toLowerCase(Locale.ROOT);
        if (!Set.of("followup", "answer").contains(intent)) {
            throw new IllegalArgumentException("intent must be followup or answer");
        }
        String rawReply = root.path("reply").asText("").strip();
        String reply = clip(sanitizeDisplayText(rawReply, session.idIndex, session.projectsById), 600);
        if ("followup".equals(intent) && reply.isEmpty()) {
            throw new IllegalArgumentException("reply is required for followup intent");
        }
        String rawSummary = root.path("answerSummary").asText("").strip();
        String summary = clip(sanitizeDisplayText(rawSummary, session.idIndex, session.projectsById), 200);
        return new FreeTextDecision(intent, reply, summary);
    }

    private PreparedProposal parseProposalResponse(String raw, Session session, boolean allowNewProjects) throws Exception {
        JsonNode root = JSON.readTree(stripFence(raw));
        if (!root.isObject()) throw new IllegalArgumentException("Expected JSON object");

        List<NewProjectSpec> newProjects = new ArrayList<>();
        Map<String, NewProjectSpec> newProjectByKey = new LinkedHashMap<>();
        JsonNode npArr = root.get("newProjects");
        if (npArr != null && npArr.isArray() && !npArr.isEmpty()) {
            if (!allowNewProjects) {
                throw new IllegalArgumentException("newProjects is not allowed when applying saved rules");
            }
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

        Set<String> validActivityIds = session.allPendingById.keySet();
        Set<String> validRealProjects = session.projectsById.keySet();
        Set<String> newProjectKeys = newProjectByKey.keySet();

        Map<String, String> assignedByActivity = new LinkedHashMap<>();
        JsonNode assignArr = root.get("assignments");
        if (assignArr != null && assignArr.isArray()) {
            for (JsonNode item : assignArr) {
                String rawAid = item.path("activityId").asText("").strip();
                String rawPid = item.path("projectId").asText("").strip();
                List<String> aids = session.idIndex.resolveActivities(rawAid, validActivityIds);
                if (aids.isEmpty()) {
                    throw new IllegalArgumentException("Unknown activityId: " + rawAid);
                }
                String pid = session.idIndex.resolveProject(rawPid, newProjectKeys, validRealProjects);
                if (pid == null) {
                    throw new IllegalArgumentException("Unknown projectId: " + rawPid);
                }
                for (String aid : aids) {
                    assignedByActivity.put(aid, pid);
                }
            }
        }

        Set<String> dismissedIds = new LinkedHashSet<>();
        JsonNode disArr = root.get("dismissedActivityIds");
        if (disArr != null && disArr.isArray()) {
            for (JsonNode d : disArr) {
                String rawAid = d.asText("").strip();
                List<String> aids = session.idIndex.resolveActivities(rawAid, validActivityIds);
                if (aids.isEmpty()) {
                    throw new IllegalArgumentException("Unknown dismissed activityId: " + rawAid);
                }
                for (String aid : aids) {
                    if (!assignedByActivity.containsKey(aid)) dismissedIds.add(aid);
                }
            }
        }

        Set<String> deferredIds = new LinkedHashSet<>();
        JsonNode defArr = root.get("deferredActivityIds");
        if (defArr != null && defArr.isArray()) {
            for (JsonNode d : defArr) {
                String rawAid = d.asText("").strip();
                List<String> aids = session.idIndex.resolveActivities(rawAid, validActivityIds);
                if (aids.isEmpty()) {
                    throw new IllegalArgumentException("Unknown deferred activityId: " + rawAid);
                }
                for (String aid : aids) {
                    if (!assignedByActivity.containsKey(aid) && !dismissedIds.contains(aid)) {
                        deferredIds.add(aid);
                    }
                }
            }
        }

        List<AliasAddition> aliasAdditions = new ArrayList<>();
        JsonNode aliasArr = root.get("aliasAdditions");
        if (aliasArr != null && aliasArr.isArray()) {
            for (JsonNode a : aliasArr) {
                String pid = session.idIndex.resolveProject(a.path("projectId").asText("").strip(), newProjectKeys, validRealProjects);
                String alias = a.path("alias").asText("").strip();
                if (pid != null && !alias.isEmpty() && aliasAdditions.size() < 40) {
                    aliasAdditions.add(new AliasAddition(pid, clip(alias, 100)));
                }
            }
        }

        List<String> newPreferences = new ArrayList<>();
        if (allowNewProjects) {
            JsonNode prefArr = root.get("newPreferences");
            if (prefArr != null && prefArr.isArray()) {
                for (JsonNode p : prefArr) {
                    String rule = clip(sanitizeDisplayText(p.asText("").strip(), session.idIndex, session.projectsById), 200);
                    if (!rule.isEmpty() && newPreferences.size() < 10) {
                        newPreferences.add(rule);
                    }
                }
            }
        }

        List<String> matchedRules = new ArrayList<>();
        JsonNode matchedArr = root.get("matchedRules");
        if (matchedArr != null && matchedArr.isArray()) {
            for (JsonNode r : matchedArr) {
                String text = clip(sanitizeDisplayText(r.asText("").strip(), session.idIndex, session.projectsById), 200);
                if (!text.isEmpty() && matchedRules.size() < 20 && !matchedRules.contains(text)) {
                    matchedRules.add(text);
                }
            }
        }

        // Second-stage fan-out: when new projects or aliases are introduced, match remaining pending records uniquely.
        Map<String, Integer> aliasMatchedByProject = new HashMap<>();
        int totalAliasMatched = 0;
        if (!newProjects.isEmpty() || !aliasAdditions.isEmpty()) {
            record CandidateProject(String id, String name, List<String> aliases, String source) {}
            Map<String, List<String>> extraAliases = new HashMap<>();
            for (AliasAddition add : aliasAdditions) {
                extraAliases.computeIfAbsent(add.projectId(), k -> new ArrayList<>()).add(add.alias());
            }
            List<CandidateProject> candidates = new ArrayList<>();
            for (WorkspaceProject p : session.projectsById.values()) {
                List<String> merged = new ArrayList<>();
                if (p.aliases() != null) merged.addAll(p.aliases());
                merged.addAll(extraAliases.getOrDefault(p.id(), List.of()));
                candidates.add(new CandidateProject(p.id(), p.name(), merged, p.source()));
            }
            for (NewProjectSpec np : newProjects) {
                List<String> merged = new ArrayList<>(np.aliases());
                merged.addAll(extraAliases.getOrDefault(np.clientKey(), List.of()));
                candidates.add(new CandidateProject(np.clientKey(), np.name(), merged, "manual"));
            }
            Set<String> touchedProjects = new HashSet<>(newProjectKeys);
            for (AliasAddition add : aliasAdditions) touchedProjects.add(add.projectId());

            for (var entry : session.allPendingById.entrySet()) {
                String aid = entry.getKey();
                if (assignedByActivity.containsKey(aid) || dismissedIds.contains(aid) || deferredIds.contains(aid)) continue;
                WorkspaceActivity act = entry.getValue();
                String text = act.title() + " " + (act.description() == null ? "" : act.description());
                String matchedPid = null;
                int hits = 0;
                for (CandidateProject cp : candidates) {
                    if ("memory".equals(cp.source())
                            && cp.name().codePointCount(0, cp.name().length()) > MAX_MEMORY_PROJECT_NAME_CHARS) {
                        continue;
                    }
                    if (!newProjectKeys.contains(cp.id()) && ontology.isRejected(aid, cp.id())) continue;
                    if (OntologyService.isHighConfidenceTextMatch(text, cp.name(), cp.aliases())) {
                        matchedPid = cp.id();
                        hits++;
                        if (hits > 1) break;
                    }
                }
                if (hits == 1 && touchedProjects.contains(matchedPid)) {
                    assignedByActivity.put(aid, matchedPid);
                    aliasMatchedByProject.merge(matchedPid, 1, Integer::sum);
                    totalAliasMatched++;
                }
            }
        }

        // Enforce bounded BatchPlan decision budget
        if (assignedByActivity.size() + dismissedIds.size() + deferredIds.size() > MAX_BATCH_DECISIONS) {
            throw new IllegalArgumentException("Proposal exceeds maximum batch decision limit");
        }

        List<ActivityDecision> decisions = new ArrayList<>();
        Map<String, List<ActivitySnippet>> grouped = new LinkedHashMap<>();
        for (var entry : assignedByActivity.entrySet()) {
            decisions.add(new ActivityDecision(entry.getKey(), "assign", entry.getValue()));
            grouped.computeIfAbsent(entry.getValue(), k -> new ArrayList<>())
                    .add(toSnippet(session.allPendingById.get(entry.getKey())));
        }
        List<ActivitySnippet> dismissedSnippets = new ArrayList<>();
        for (String aid : dismissedIds) {
            decisions.add(new ActivityDecision(aid, "dismiss", ""));
            if (dismissedSnippets.size() < MAX_PREVIEW_SAMPLES) {
                dismissedSnippets.add(toSnippet(session.allPendingById.get(aid)));
            }
        }
        List<ActivitySnippet> deferredSnippets = new ArrayList<>();
        for (String aid : deferredIds) {
            decisions.add(new ActivityDecision(aid, "defer", ""));
            if (deferredSnippets.size() < MAX_PREVIEW_SAMPLES) {
                deferredSnippets.add(toSnippet(session.allPendingById.get(aid)));
            }
        }

        List<ProposalProjectGroup> groups = new ArrayList<>();
        for (var entry : grouped.entrySet()) {
            String pid = entry.getKey();
            boolean isNew = newProjectByKey.containsKey(pid);
            String name = isNew ? newProjectByKey.get(pid).name() : session.projectsById.get(pid).name();
            List<ActivitySnippet> allItems = entry.getValue();
            List<ActivitySnippet> samples = allItems.stream().limit(MAX_PREVIEW_SAMPLES).toList();
            groups.add(new ProposalProjectGroup(pid, name, isNew, samples,
                    allItems.size(), aliasMatchedByProject.getOrDefault(pid, 0)));
        }

        BatchPlan plan = new BatchPlan(newProjects, aliasAdditions, decisions, newPreferences);
        int total = assignedByActivity.size() + dismissedIds.size() + deferredIds.size();
        ProposalView view = new ProposalView(List.copyOf(newProjects), List.copyOf(groups),
                List.copyOf(dismissedSnippets), List.copyOf(deferredSnippets),
                List.copyOf(aliasAdditions), List.copyOf(newPreferences),
                total, dismissedIds.size(), deferredIds.size(), totalAliasMatched, List.copyOf(matchedRules));
        return new PreparedProposal(view, plan);
    }

    static String sanitizeDisplayText(String text, IdIndex idIndex, Map<String, WorkspaceProject> projectsById) {
        if (text == null || text.isBlank()) return "";
        Set<String> clusterAliases = idIndex.clusterAliasToIds().keySet();
        Set<String> projectAliases = idIndex.projectAliasToId().keySet();
        Set<String> realProjectNames = new HashSet<>();
        projectsById.values().forEach(p -> { if (p.name() != null) realProjectNames.add(p.name().strip()); });

        // 1. Strip parenthesized groups whose content consists solely of internal session aliases (e.g. "（C1、C3）", "(A1)", "(P1)").
        StringBuilder afterParens = new StringBuilder();
        Matcher parenMatcher = PAREN_GROUP.matcher(text);
        while (parenMatcher.find()) {
            if (isOnlyInternalCodes(parenMatcher.group(1), clusterAliases, projectAliases)) {
                parenMatcher.appendReplacement(afterParens, "");
            } else {
                parenMatcher.appendReplacement(afterParens, Matcher.quoteReplacement(parenMatcher.group(0)));
            }
        }
        parenMatcher.appendTail(afterParens);
        String out = afterParens.toString();

        // 2. Replace any standalone project aliases (longest first, e.g. P10 before P1) with readable project names.
        List<String> sortedProjectAliases = projectAliases.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
        for (String pAlias : sortedProjectAliases) {
            if (realProjectNames.contains(pAlias)) continue;
            WorkspaceProject proj = projectsById.get(idIndex.projectAliasToId().get(pAlias));
            if (proj == null || proj.name() == null || proj.name().isBlank()) continue;
            String name = proj.name().strip();
            Pattern duplicatePattern = Pattern.compile(Pattern.quote(name) + "\\s+" + Pattern.quote(pAlias) + "(?![A-Za-z0-9_])");
            out = duplicatePattern.matcher(out).replaceAll(Matcher.quoteReplacement(name));
            Pattern standalonePattern = Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(pAlias) + "(?![A-Za-z0-9_])");
            out = standalonePattern.matcher(out).replaceAll(Matcher.quoteReplacement(name));
        }

        // 3. Remove any stray cluster alias sequences outside parentheses (longest first, e.g. C30 before C3).
        if (!clusterAliases.isEmpty()) {
            List<String> sortedClusterAliases = clusterAliases.stream()
                    .sorted(Comparator.comparingInt(String::length).reversed())
                    .map(Pattern::quote)
                    .toList();
            String tokenAlt = String.join("|", sortedClusterAliases);
            Pattern seqPattern = Pattern.compile("(?<![A-Za-z0-9_])(?:" + tokenAlt + ")(?:[\\s,，、;；/&~\\-—–]+(?:" + tokenAlt + "))*(?![A-Za-z0-9_])");
            out = seqPattern.matcher(out).replaceAll("");
        }

        // 4. Clean up redundant whitespace and punctuation artifacts.
        out = out.replaceAll("[ \\t]{2,}", " ");
        out = out.replaceAll("\\s+([？?！!。，,：:；;])", "$1");
        out = out.replaceAll("([（(])\\s+", "$1");
        out = out.replaceAll("\\s+([）)])", "$1");
        out = out.replaceAll("（\\s*）|\\(\\s*\\)", "");
        return out.strip();
    }

    private static boolean isOnlyInternalCodes(String inner, Set<String> clusterAliases, Set<String> projectAliases) {
        if (inner == null || inner.isBlank()) return false;
        String[] parts = CODE_SEPARATOR.split(inner.strip());
        boolean sawCode = false;
        for (String part : parts) {
            if (part.isEmpty()) continue;
            if (clusterAliases.contains(part) || projectAliases.contains(part) || NEW_KEY_TOKEN.matcher(part).matches()) {
                sawCode = true;
            } else {
                return false;
            }
        }
        return sawCode;
    }

    private SessionView toView(Session session) {
        List<QuestionView> qViews = session.questions.stream().map(q -> {
            List<ActivitySnippet> allItems = q.activityIds().stream()
                    .map(session.allPendingById::get)
                    .filter(Objects::nonNull)
                    .map(this::toSnippet)
                    .toList();
            List<ActivitySnippet> samples = allItems.stream().limit(MAX_PREVIEW_SAMPLES).toList();
            return new QuestionView(q.id(), q.category(), q.inferredProject(), q.prompt(),
                    samples, allItems.size(), q.options(),
                    List.copyOf(session.followUpsByQuestion.getOrDefault(q.id(), List.of())));
        }).toList();
        return new SessionView(session.id, session.answers.size(), session.questions.size(),
                session.allPendingById.size(), qViews, List.copyOf(session.answers),
                session.proposal == null ? null : session.proposal.view());
    }

    private ActivitySnippet toSnippet(WorkspaceActivity a) {
        String desc = a.description() == null ? "" : clip(a.description().strip(), MAX_SNIPPET_DESCRIPTION_CHARS);
        List<String> evidence = extractAvailableEvidence(a.evidence(), MAX_SNIPPET_EVIDENCE, MAX_SNIPPET_EVIDENCE_CHARS);
        return new ActivitySnippet(a.id(), a.title(), desc, a.start(), a.end(), a.apps(), evidence);
    }

    private static List<String> extractAvailableEvidence(List<Evidence> raw, int maxItems, int maxChars) {
        if (raw == null || raw.isEmpty() || maxItems <= 0) return List.of();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<String> out = new ArrayList<>();
        for (Evidence ev : raw) {
            if (ev == null || !ev.available()) continue;
            String text = ev.text() == null ? "" : ev.text().strip();
            if (text.isEmpty()) continue;
            String clipped = clip(text, maxChars).strip();
            if (clipped.isEmpty()) continue;
            if (seen.add(normalize(clipped))) {
                out.add(clipped);
                if (out.size() >= maxItems) break;
            }
        }
        return List.copyOf(out);
    }

    private String buildStartPrompt(List<ActivityCluster> clusters, List<WorkspaceProject> projects,
                                    Map<String, List<String>> projectSamples, IdIndex idIndex,
                                    List<PreferenceRule> preferences) {
        StringBuilder sb = new StringBuilder();
        boolean zh = lang.code().startsWith("zh");
        sb.append(zh
                ? "你是个人工作项目整理助手。下面的 pendingClusters 已按规范化标题聚合成簇（每个簇包含 count 条历史记录，你的选择会自动扇出到该簇的全部历史记录）。请按两步生成 1 到 4 个高杠杆澄清问题：\n"
                  + "第一步（先推测项目名称）：根据每组聚类活动的标题、摘要和应用线索，先提炼最贴切、具体、简短的工作项目名称，写入 inferredProject（若该组明显是日常杂务/非项目则留空）。\n"
                  + "第二步（再提供贴合候选）：围绕推测出的项目名称提出自然语言确认问题，并给出 2 到 4 个清晰可点选的候选选项（如采用推测项目名新建、语义确实相关的已有项目、折叠为日常杂务、或暂留稍后处理）。\n"
                  + "严格约束：\n"
                  + "- 仅当某个已有项目在名称、描述、别名或 sampleActivities 上与当前活动簇存在明确语义关联时，才可将其纳入提问或选项；严禁将无关或测试占位项目强行塞入。\n"
                  + "- 短 id（如 C1、P1）仅用于 JSON 的 activityIds/activityId/projectId 字段；严禁在 category、inferredProject、prompt、options[].title、options[].description 等用户展示文案中出现任何 C1/P1/A1 内部编号，已有项目必须写可读项目名。\n"
                  + "- 严禁编造不存在的 ID，不要声称任务已完成。\n"
                : "You are a personal work-project organizer. pendingClusters below are pre-clustered by normalized title (each cluster represents `count` historical records; decisions fan out automatically to all members). Generate 1 to 4 high-leverage clarification questions in two steps:\n"
                  + "Step 1 (Infer project names first): From each cluster's title, summary, and apps, infer the most accurate, specific, concise project name and write it into inferredProject (leave empty if clearly daily misc / non-project).\n"
                  + "Step 2 (Then provide relevant candidates): Phrase a natural-language question around that inferred name with 2 to 4 clear options (create with the inferred name, a semantically related existing project, fold as daily misc, or defer for later).\n"
                  + "Strict rules:\n"
                  + "- Include an existing project ONLY when clearly semantically related via name, description, aliases, or sampleActivities; NEVER force unrelated or placeholder projects.\n"
                  + "- Short ids (e.g. C1, P1) are ONLY for JSON activityIds/activityId/projectId fields; NEVER include C1/P1/A1 codes in user-facing text.\n"
                  + "- Never invent IDs or claim task completion.\n");
        sb.append("\nExisting projects (JSON):\n").append(toJson(formatPromptProjects(projects, idIndex, projectSamples, true)));
        sb.append("\n\nPersisted user preference rules:\n").append(formatPreferences(preferences));
        sb.append("\n\nPending activity clusters (JSON):\n").append(toJson(formatPromptClusters(clusters, idIndex, true)));
        sb.append("\n\nReturn ONLY a JSON object with schema:\n")
                .append("{\"questions\":[{\"id\":\"q1\",\"category\":\"short topic\",\"inferredProject\":\"concise inferred project name or empty\",\"prompt\":\"clear natural-language question without C1/P1 codes\",\"activityIds\":[\"C1\"],")
                .append("\"options\":[{\"key\":\"opt1\",\"title\":\"readable candidate option without P1 code\",\"description\":\"effect\",\"recommended\":true},{\"key\":\"opt2\",\"title\":\"...\",\"description\":\"...\",\"recommended\":false}]}],")
                .append("\"preAssigned\":[{\"activityId\":\"C2\",\"projectId\":\"P1\"}]}");
        return sb.toString();
    }

    private String buildApplyRulesPrompt(Session session) {
        StringBuilder sb = new StringBuilder();
        boolean zh = lang.code().startsWith("zh");
        sb.append(zh
                ? "请严格依据下方“已记住的用户归类偏好规则”，对 pendingClusters 中的活动簇进行保守匹配，生成批量预整理草案 JSON。\n"
                  + "严格约束：\n"
                  + "- 宁漏勿错：仅当某个簇明确符合某条已保存规则时，才输出对应动作；规则未覆盖或存在歧义的簇必须留空不输出。\n"
                  + "- 严禁创建新项目（不得输出 newProjects，也不得编造项目 ID）；归入项目只允许使用 Existing projects 中的短 id（如 P1）。\n"
                  + "- 明确属于日常杂务/可折叠的放入 dismissedActivityIds；明确属于暂留/暂不立项/观察中的放入 deferredActivityIds。\n"
                  + "- 将实际命中的规则摘要写入 matchedRules，不得在 matchedRules 中出现 C1/P1 等内部短编号，不得声称任务已完成。\n"
                : "Strictly apply the saved user preference rules below to match pendingClusters conservatively and produce a batch pre-organization proposal JSON.\n"
                  + "Strict rules:\n"
                  + "- Be conservative: emit an action ONLY when a cluster clearly matches a saved rule; omit uncovered or ambiguous clusters.\n"
                  + "- NEVER create new projects (no newProjects) or invent IDs; assignments may only reference existing project short ids (e.g. P1).\n"
                  + "- Put clearly foldable misc clusters in dismissedActivityIds; put clearly deferred/hold-for-later clusters in deferredActivityIds.\n"
                  + "- List concise matched rule descriptions in matchedRules without internal C1/P1 codes, and never claim task completion.\n");
        sb.append("\nExisting projects:\n").append(toJson(formatPromptProjects(session.promptProjects, session.idIndex, session.projectSampleActivities, true)));
        sb.append("\n\nPersisted user preference rules:\n").append(formatPreferences(session.preferences));
        sb.append("\n\nPending activity clusters:\n").append(toJson(formatPromptClusters(session.clusters, session.idIndex, true)));
        sb.append("\n\nReturn ONLY a JSON object with schema:\n")
                .append("{\"assignments\":[{\"activityId\":\"C1\",\"projectId\":\"P1\"}],")
                .append("\"dismissedActivityIds\":[\"C2\"],")
                .append("\"deferredActivityIds\":[\"C3\"],")
                .append("\"matchedRules\":[\"concise matched rule summary without C1/P1 codes\"]}");
        return sb.toString();
    }

    private String buildFreeTextPrompt(Session session, InternalQuestion question, String userMessage) {
        StringBuilder sb = new StringBuilder();
        boolean zh = lang.code().startsWith("zh");
        sb.append(zh
                ? "用户正在「AI 智能整理」的当前问题下输入了一段自由文本。请判断用户意图：\n"
                  + "- 如果用户是在提问、求证或想了解某个项目/活动是什么（例如带问号、“xxx是什么”、“有哪些记录”、“为什么推荐这个”），返回 intent=\"followup\"，并在 reply 中仅基于下方本地项目与活动事实给出简明直接的解释（未填写描述或无关联记录时如实说明，严禁编造）。\n"
                  + "- 如果用户明确给出了归类决定（例如“归入某某项目”、“新建一个叫某某的项目”、“这些算日常杂务”、“暂留/暂不立项/先跳过”），返回 intent=\"answer\"，并在 answerSummary 中给出简短归类决定摘要。\n"
                  + "严禁在 reply 或 answerSummary 中出现 C1/A1/P1 等内部短编号，不要声称任务已完成。\n"
                : "The user submitted free text on the current clarification question. Classify their intent:\n"
                  + "- If the user is asking a question or seeking background about a project or activities, return intent=\"followup\" and answer concisely in reply using ONLY the local facts below.\n"
                  + "- If the user gave a clear classification decision (assign, create new project, fold as misc, defer/skip), return intent=\"answer\" with a brief answerSummary.\n"
                  + "Never include internal short codes (C1/A1/P1) in reply or answerSummary, and never claim task completion.\n");

        Map<String, Object> qMap = new LinkedHashMap<>();
        qMap.put("category", question.category());
        if (!question.inferredProject().isEmpty()) qMap.put("inferredProject", question.inferredProject());
        qMap.put("prompt", question.prompt());
        qMap.put("options", question.options().stream().map(o -> Map.of("title", o.title(), "description", o.description())).toList());
        qMap.put("affectedCount", question.activityIds().size());
        qMap.put("affectedActivities", question.activityIds().stream()
                .limit(MAX_PREVIEW_SAMPLES)
                .map(session.allPendingById::get).filter(Objects::nonNull)
                .map(a -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("title", clip(a.title(), 120));
                    if (a.start() != null) {
                        row.put("date", a.start().atZone(ZoneOffset.UTC).toLocalDate().toString());
                    }
                    row.put("apps", a.apps() == null ? List.of() : a.apps());
                    if (a.description() != null && !a.description().isBlank()) {
                        row.put("summary", clip(a.description().strip(), MAX_FOLLOWUP_SUMMARY_CHARS));
                    }
                    List<String> evs = extractAvailableEvidence(a.evidence(), MAX_FOLLOWUP_EVIDENCE, MAX_FOLLOWUP_EVIDENCE_CHARS);
                    if (!evs.isEmpty()) {
                        row.put("evidence", evs);
                    }
                    return row;
                })
                .toList());
        sb.append("\nCurrent question:\n").append(toJson(qMap));

        List<Map<String, Object>> projectFacts = new ArrayList<>();
        for (WorkspaceProject p : session.promptProjects) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", clip(p.name(), 80));
            row.put("source", p.source());
            if (p.description() != null && !p.description().isBlank()) row.put("description", clip(p.description(), 160));
            if (p.aliases() != null && !p.aliases().isEmpty()) row.put("aliases", p.aliases().stream().limit(MAX_PROMPT_ALIASES).toList());
            row.put("activityCount", p.activityCount());
            row.put("dayCount", p.dayCount());
            List<String> samples = session.projectSampleActivities.getOrDefault(p.id(), List.of());
            if (!samples.isEmpty()) row.put("sampleActivities", samples);
            projectFacts.add(row);
        }
        sb.append("\n\nKnown local projects (facts):\n").append(toJson(projectFacts));

        List<FollowUpView> history = session.followUpsByQuestion.getOrDefault(question.id(), List.of());
        if (!history.isEmpty()) {
            sb.append("\n\nPrior follow-ups on this question:\n").append(toJson(history));
        }
        sb.append("\n\nUser input:\n").append(userMessage);
        sb.append("\n\nReturn ONLY a JSON object with schema:\n")
                .append("{\"intent\":\"followup\",\"reply\":\"concise factual answer\",\"answerSummary\":\"\"}")
                .append(" OR ")
                .append("{\"intent\":\"answer\",\"reply\":\"\",\"answerSummary\":\"short summary of user's decision\"}");
        return sb.toString();
    }

    private String buildProposalPrompt(Session session) {
        StringBuilder sb = new StringBuilder();
        boolean zh = lang.code().startsWith("zh");
        sb.append(zh
                ? "根据用户的澄清回答，生成最终的结构化整理草案 JSON。所有 activityId 必须使用待整理簇短 id（如 C1，服务端会自动展开到该簇全部历史记录），所有 projectId 必须使用已有项目短 id（如 P1）或你在 newProjects 中声明的 clientKey。用户选择“日常杂务/折叠”的写入 dismissedActivityIds；用户选择“暂留/暂不立项/跳过”的写入 deferredActivityIds（不要留空丢弃）。newPreferences 中不要出现 C1/A1/P1 内部编号。不得编造 ID，不得声称任务已完成。\n"
                : "Generate the final structured organization proposal JSON based on the user's clarification answers. Every activityId must use a cluster short id (e.g. C1; the server fans out to all matching historical records), and every projectId must be an existing project short id (e.g. P1) or a clientKey declared in newProjects. Put foldable misc clusters in dismissedActivityIds and deferred/hold-for-later/skipped clusters in deferredActivityIds. Do not put C1/A1/P1 codes inside newPreferences. Never invent IDs or claim task completion.\n");
        sb.append("\nExisting projects:\n").append(toJson(formatPromptProjects(session.promptProjects, session.idIndex, session.projectSampleActivities, false)));
        sb.append("\n\nPersisted user preference rules:\n").append(formatPreferences(session.preferences));
        sb.append("\n\nPending activity clusters:\n").append(toJson(formatPromptClusters(session.clusters, session.idIndex, false)));
        sb.append("\n\nQuestions & user answers:\n").append(toJson(buildQaPairs(session)));
        sb.append("\n\nReturn ONLY a JSON object with schema:\n")
                .append("{\"newProjects\":[{\"clientKey\":\"new:1\",\"name\":\"...\",\"description\":\"...\",\"aliases\":[\"...\"]}],")
                .append("\"assignments\":[{\"activityId\":\"C1\",\"projectId\":\"P1\"}],")
                .append("\"dismissedActivityIds\":[\"C2\"],")
                .append("\"deferredActivityIds\":[\"C3\"],")
                .append("\"aliasAdditions\":[{\"projectId\":\"P1\",\"alias\":\"...\"}],")
                .append("\"newPreferences\":[\"concise reusable preference rule\"]}");
        return sb.toString();
    }

    private List<Map<String, Object>> formatPromptProjects(List<WorkspaceProject> projects, IdIndex idIndex,
                                                           Map<String, List<String>> projectSamples,
                                                           boolean includeContext) {
        List<Map<String, Object>> rows = new ArrayList<>(projects.size());
        for (WorkspaceProject p : projects) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", idIndex.projectIdToAlias().getOrDefault(p.id(), p.id()));
            row.put("name", clip(p.name(), 80));
            List<String> aliases = p.aliases() == null ? List.of()
                    : p.aliases().stream().limit(MAX_PROMPT_ALIASES).map(a -> clip(a, 40)).toList();
            if (!aliases.isEmpty()) row.put("aliases", aliases);
            if (includeContext) {
                if (p.description() != null && !p.description().isBlank()) {
                    row.put("description", clip(p.description(), 100));
                }
                List<String> samples = projectSamples == null ? List.of()
                        : projectSamples.getOrDefault(p.id(), List.of()).stream()
                                .limit(2)
                                .map(s -> clip(s, 60))
                                .toList();
                if (!samples.isEmpty()) row.put("sampleActivities", samples);
            }
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> formatPromptClusters(List<ActivityCluster> clusters,
                                                           IdIndex idIndex, boolean includeSummary) {
        List<Map<String, Object>> rows = new ArrayList<>(clusters.size());
        for (int i = 0; i < clusters.size(); i++) {
            ActivityCluster c = clusters.get(i);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", "C" + (i + 1));
            row.put("title", c.representativeTitle());
            row.put("count", c.memberIds().size());
            if (c.earliestStart() != null && c.latestStart() != null) {
                String startDay = c.earliestStart().atZone(ZoneOffset.UTC).toLocalDate().toString();
                String endDay = c.latestStart().atZone(ZoneOffset.UTC).toLocalDate().toString();
                row.put("dateRange", startDay.equals(endDay) ? startDay : startDay + ".." + endDay);
            }
            if (includeSummary && c.sampleSummary() != null && !c.sampleSummary().isBlank()) {
                row.put("summary", c.sampleSummary());
            }
            if (c.apps() != null && !c.apps().isEmpty()) {
                row.put("apps", c.apps());
            }
            row.put("status", c.status());
            if (includeSummary && c.inferredProjectId() != null && !c.inferredProjectId().isBlank()) {
                String shortPid = idIndex.projectIdToAlias().get(c.inferredProjectId());
                if (shortPid != null) row.put("currentProjectId", shortPid);
            }
            if (includeSummary && c.candidateProjectIds() != null && !c.candidateProjectIds().isEmpty()) {
                List<String> cands = c.candidateProjectIds().stream()
                        .map(id -> idIndex.projectIdToAlias().get(id))
                        .filter(Objects::nonNull)
                        .toList();
                if (!cands.isEmpty()) row.put("candidateProjectIds", cands);
            }
            rows.add(row);
        }
        return rows;
    }

    private List<Map<String, Object>> buildQaPairs(Session session) {
        List<Map<String, Object>> pairs = new ArrayList<>();
        for (int i = 0; i < session.questions.size(); i++) {
            InternalQuestion q = session.questions.get(i);
            AnswerView a = i < session.answers.size() ? session.answers.get(i) : null;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("questionId", q.id());
            if (!q.inferredProject().isEmpty()) row.put("inferredProject", q.inferredProject());
            row.put("prompt", q.prompt());
            LinkedHashSet<String> clusterAliases = new LinkedHashSet<>();
            for (String aid : q.activityIds()) {
                List<String> aliases = session.clusterAliasByFirstId.get(aid);
                if (aliases != null) clusterAliases.addAll(aliases);
            }
            row.put("activityIds", List.copyOf(clusterAliases));
            row.put("activityCount", q.activityIds().size());
            List<FollowUpView> followUps = session.followUpsByQuestion.getOrDefault(q.id(), List.of());
            if (!followUps.isEmpty()) {
                row.put("followUps", followUps);
            }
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
