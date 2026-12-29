package com.selfanalyst.ontology;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import static com.selfanalyst.ontology.Ontology.*;

/** Serializes user changes and checks live sources before every query. No model or network access. */
public final class OntologyService implements AutoCloseable {
    private static final String PERIOD_MEANING = "summary-period-not-task-duration";
    private static final int MAX_MEMORY_PROJECT_NAME_CHARS = 60;
    private static final int MAX_HIGH_CONF_SAMPLES = 50;
    private final OntologyStore store;
    private final Supplier<Snapshot> sources;
    private Snapshot snapshot;
    private UserState users;
    private boolean closed;
    private Graph cachedGraph;
    private UndoRecord lastBatch;

    private record UndoRecord(String token, UserState before, UserState after) {}

    public OntologyService(OntologyStore store, Supplier<Snapshot> sources) {
        this.store = Objects.requireNonNull(store);
        this.sources = Objects.requireNonNull(sources);
        this.users = store.users();
        // Persisted projections are never treated as current before the sources are checked.
    }

    public synchronized Map<String, Object> rebuild() {
        refresh(true);
        return statusOf(graph());
    }
    public synchronized Map<String, Object> status() { refresh(false); return statusOf(graph()); }
    private Map<String, Object> statusOf(Graph graph) {
        return Map.of("schemaVersion", 2, "entities", graph.entities.size(), "assertions", graph.assertions.size(),
                "coverage", snapshot.coverage(), "periodMeaning", PERIOD_MEANING);
    }
    private void refresh(boolean force) {
        if (closed) throw new IllegalStateException("Ontology is closed");
        Snapshot current;
        try { current = Objects.requireNonNull(sources.get()); }
        catch (RuntimeException e) { throw new IllegalStateException("Ontology sources are unavailable", e); }
        if (force || !current.equals(snapshot)) {
            store.replaceProjection(current);
            snapshot = current;
            cachedGraph = null;
        }
    }

    public synchronized Entity saveEntity(String id, String type, String name, String description, List<String> aliases) {
        refresh(false);
        if (!EDITABLE.contains(type)) throw new IllegalArgumentException("Only projects and topics can be edited");
        Map<String, Entity> entities = new LinkedHashMap<>(users.entities());
        if (id == null || id.isBlank()) id = "manual:" + UUID.randomUUID();
        else {
            id = resolve(id);
            Entity previous = entities.get(id);
            if (previous == null || !previous.editable()) throw new IllegalArgumentException("Source entities are read-only");
            if (!previous.type().equals(type)) throw new IllegalArgumentException("Entity type cannot be changed");
        }
        Entity entity = new Entity(id, type, name, description, aliases, "manual", "", null, null, List.of(), Map.of());
        entities.put(id, entity);
        if (entities.size() > 10000) throw new IllegalArgumentException("User entity limit reached");
        commit(new UserState(entities, users.decisions(), users.redirects(), users.dismissedActivities(), users.preferences(), users.deferredActivities()));
        return entity;
    }

    public synchronized void deleteEntity(String id) {
        refresh(false);
        id = resolve(id);
        if (!users.entities().containsKey(id)) throw new IllegalArgumentException("Source entities are read-only");
        final String removed = id;
        Map<String, Entity> entities = new LinkedHashMap<>(users.entities()); entities.remove(id);
        Map<String, Decision> decisions = new LinkedHashMap<>(users.decisions());
        decisions.values().removeIf(d -> d.subject().equals(removed) || d.object().equals(removed));
        Map<String, String> redirects = new LinkedHashMap<>(users.redirects());
        redirects.keySet().removeIf(key -> resolve(key).equals(removed));
        commit(new UserState(entities, decisions, redirects, users.dismissedActivities(), users.preferences(), users.deferredActivities()));
    }

    public synchronized Entity merge(String from, String to) {
        refresh(false);
        from = resolve(from); to = resolve(to);
        Entity old = users.entities().get(from), target = users.entities().get(to);
        if (old == null || target == null || from.equals(to) || !old.type().equals(target.type())) {
            throw new IllegalArgumentException("Merge requires two different manual entities of the same type");
        }
        List<String> aliases = Stream.concat(Stream.concat(target.aliases().stream(), old.aliases().stream()), Stream.of(old.name())).distinct().toList();
        Entity merged = new Entity(to, target.type(), target.name(), target.description(), aliases, "manual", "", null, null, List.of(), Map.of());
        Map<String, Entity> entities = new LinkedHashMap<>(users.entities()); entities.remove(from); entities.put(to, merged);
        Map<String, Decision> decisions = new LinkedHashMap<>();
        for (Decision d : users.decisions().values()) {
            Decision next = new Decision(d.subject().equals(from) ? to : d.subject(), d.predicate(), d.object().equals(from) ? to : d.object(), d.action());
            // A rejection survives a conflicting merge rather than silently reviving a rejected relationship.
            decisions.merge(next.key(), next, (a, b) -> "reject".equals(a.action()) ? a : b);
        }
        Map<String, String> redirects = new LinkedHashMap<>(users.redirects());
        String sourceId = from, targetId = to;
        redirects.replaceAll((k, v) -> v.equals(sourceId) ? targetId : v);
        redirects.put(from, to);
        commit(new UserState(entities, decisions, redirects, users.dismissedActivities(), users.preferences(), users.deferredActivities()));
        return merged;
    }

    public synchronized void decide(String subject, String predicate, String object, String action) {
        refresh(false);
        Graph graph = graph();
        subject = resolve(subject); object = resolve(object);
        validateRelation(graph.entities.get(subject), predicate, graph.entities.get(object));
        Decision decision = new Decision(subject, predicate, object, action);
        Map<String, Decision> decisions = new LinkedHashMap<>(users.decisions());
        Set<String> dismissed = new LinkedHashSet<>(users.dismissedActivities());
        Set<String> deferred = new LinkedHashSet<>(users.deferredActivities());
        // A confirmed project assignment replaces other confirmed assignments for that activity and restores it if dismissed or deferred.
        if ("confirm".equals(action) && "relatedTo".equals(predicate) && "activity".equals(graph.entities.get(subject).type())) {
            String activity = subject;
            decisions.replaceAll((k, d) -> d.subject().equals(activity) && d.predicate().equals("relatedTo")
                    ? new Decision(d.subject(), d.predicate(), d.object(), "reject") : d);
            dismissed.remove(activity);
            deferred.remove(activity);
        }
        decisions.put(decision.key(), decision);
        if (decisions.size() > 100000) throw new IllegalArgumentException("Decision limit reached");
        commit(new UserState(users.entities(), decisions, users.redirects(), dismissed, users.preferences(), deferred));
    }

    /** Removing a displayed relationship records a rejection, preventing automatic resurrection. */
    public synchronized void removeRelationship(String subject, String predicate, String object) {
        decide(subject, predicate, object, "reject");
    }

    public synchronized void assignActivity(String activityId, String projectId) {
        refresh(false);
        Graph graph = graph();
        String activity = resolve(activityId);
        String project = resolve(projectId);
        Entity act = graph.entities.get(activity);
        Entity proj = graph.entities.get(project);
        if (act == null || !"activity".equals(act.type()) || proj == null || !"project".equals(proj.type())) {
            throw new IllegalArgumentException("Valid activity and project are required");
        }
        decide(activity, "relatedTo", project, "confirm");
    }

    public synchronized void setActivityDismissed(String activityId, boolean dismissed) {
        refresh(false);
        Graph graph = graph();
        String activity = resolve(activityId);
        Entity act = graph.entities.get(activity);
        if (act == null || !"activity".equals(act.type())) {
            throw new IllegalArgumentException("Activity not found");
        }
        Set<String> nextDismissed = new LinkedHashSet<>(users.dismissedActivities());
        Set<String> nextDeferred = new LinkedHashSet<>(users.deferredActivities());
        Map<String, Decision> decisions = new LinkedHashMap<>(users.decisions());
        if (dismissed) {
            nextDismissed.add(activity);
            nextDeferred.remove(activity);
            decisions.replaceAll((k, d) -> d.subject().equals(activity) && d.predicate().equals("relatedTo") && "confirm".equals(d.action())
                    ? new Decision(d.subject(), d.predicate(), d.object(), "reject") : d);
        } else {
            nextDismissed.remove(activity);
        }
        commit(new UserState(users.entities(), decisions, users.redirects(), nextDismissed, users.preferences(), nextDeferred));
    }

    public synchronized void setActivityDeferred(String activityId, boolean deferred) {
        refresh(false);
        Graph graph = graph();
        String activity = resolve(activityId);
        Entity act = graph.entities.get(activity);
        if (act == null || !"activity".equals(act.type())) {
            throw new IllegalArgumentException("Activity not found");
        }
        Set<String> nextDismissed = new LinkedHashSet<>(users.dismissedActivities());
        Set<String> nextDeferred = new LinkedHashSet<>(users.deferredActivities());
        if (deferred) {
            nextDeferred.add(activity);
            nextDismissed.remove(activity);
        } else {
            nextDeferred.remove(activity);
        }
        commit(new UserState(users.entities(), users.decisions(), users.redirects(), nextDismissed, users.preferences(), nextDeferred));
    }

    public synchronized int restoreAllDeferred() {
        refresh(false);
        int count = users.deferredActivities().size();
        if (count == 0) return 0;
        commit(new UserState(users.entities(), users.decisions(), users.redirects(),
                users.dismissedActivities(), users.preferences(), Set.of()));
        return count;
    }

    public synchronized void deletePreference(String preferenceId) {
        refresh(false);
        String id = required(preferenceId, 128, "preference id");
        List<PreferenceRule> next = users.preferences().stream().filter(p -> !p.id().equals(id)).toList();
        if (next.size() == users.preferences().size()) {
            throw new IllegalArgumentException("Preference rule not found");
        }
        commit(new UserState(users.entities(), users.decisions(), users.redirects(), users.dismissedActivities(), next, users.deferredActivities()));
    }

    public synchronized List<PreferenceRule> preferences() {
        refresh(false);
        return users.preferences();
    }

    public synchronized BatchResult applyBatch(BatchPlan plan) {
        Objects.requireNonNull(plan, "plan");
        refresh(false);
        Graph graph = graph();
        UserState before = users;

        Map<String, Entity> entities = new LinkedHashMap<>(users.entities());
        Map<String, Decision> decisions = new LinkedHashMap<>(users.decisions());
        Set<String> dismissed = new LinkedHashSet<>(users.dismissedActivities());
        Set<String> deferred = new LinkedHashSet<>(users.deferredActivities());
        List<PreferenceRule> preferences = new ArrayList<>(users.preferences());

        Map<String, Entity> allEntities = new LinkedHashMap<>(graph.entities);
        Map<String, String> keyMap = new LinkedHashMap<>();
        List<Entity> createdProjects = new ArrayList<>();

        for (NewProjectSpec spec : plan.newProjects()) {
            String newId = "manual:" + UUID.randomUUID();
            Entity project = new Entity(newId, "project", spec.name(), spec.description(), spec.aliases(),
                    "manual", "", null, null, List.of(), Map.of());
            entities.put(newId, project);
            allEntities.put(newId, project);
            createdProjects.add(project);
            if (!spec.clientKey().isEmpty()) {
                keyMap.put(spec.clientKey(), newId);
            }
        }
        if (entities.size() > 10000) throw new IllegalArgumentException("User entity limit reached");

        for (AliasAddition addition : plan.aliasAdditions()) {
            String pid = keyMap.getOrDefault(addition.projectId(), resolve(addition.projectId()));
            Entity existing = entities.get(pid);
            if (existing == null || !existing.editable() || !"project".equals(existing.type())) {
                continue;
            }
            boolean duplicate = existing.aliases().stream().anyMatch(a -> normalize(a).equals(normalize(addition.alias())))
                    || normalize(existing.name()).equals(normalize(addition.alias()));
            if (!duplicate && existing.aliases().size() < 30) {
                List<String> updatedAliases = new ArrayList<>(existing.aliases());
                updatedAliases.add(addition.alias());
                Entity updated = new Entity(existing.id(), existing.type(), existing.name(), existing.description(),
                        updatedAliases, existing.source(), existing.sourceRef(), existing.start(), existing.end(),
                        existing.evidence(), existing.attributes());
                entities.put(pid, updated);
                allEntities.put(pid, updated);
            }
        }

        int assignedCount = 0;
        int dismissedCount = 0;
        int deferredCount = 0;
        int skippedCount = 0;

        for (ActivityDecision step : plan.activityDecisions()) {
            String activityId = resolve(step.activityId());
            Entity activity = allEntities.get(activityId);
            if (activity == null || !"activity".equals(activity.type())) {
                skippedCount++;
                continue;
            }
            switch (step.action()) {
                case "assign" -> {
                    String pid = keyMap.getOrDefault(step.projectId(), resolve(step.projectId()));
                    Entity project = allEntities.get(pid);
                    if (project == null || !"project".equals(project.type())) {
                        throw new IllegalArgumentException("Target project not found: " + step.projectId());
                    }
                    decisions.replaceAll((k, d) -> d.subject().equals(activityId) && d.predicate().equals("relatedTo")
                            ? new Decision(d.subject(), d.predicate(), d.object(), "reject") : d);
                    Decision confirm = new Decision(activityId, "relatedTo", pid, "confirm");
                    decisions.put(confirm.key(), confirm);
                    dismissed.remove(activityId);
                    deferred.remove(activityId);
                    assignedCount++;
                }
                case "reject" -> {
                    String pid = keyMap.getOrDefault(step.projectId(), resolve(step.projectId()));
                    Entity project = allEntities.get(pid);
                    if (project == null || !"project".equals(project.type())) {
                        skippedCount++;
                        continue;
                    }
                    Decision reject = new Decision(activityId, "relatedTo", pid, "reject");
                    decisions.put(reject.key(), reject);
                }
                case "dismiss" -> {
                    dismissed.add(activityId);
                    deferred.remove(activityId);
                    decisions.replaceAll((k, d) -> d.subject().equals(activityId) && d.predicate().equals("relatedTo") && "confirm".equals(d.action())
                            ? new Decision(d.subject(), d.predicate(), d.object(), "reject") : d);
                    dismissedCount++;
                }
                case "restore" -> dismissed.remove(activityId);
                case "defer" -> {
                    deferred.add(activityId);
                    dismissed.remove(activityId);
                    deferredCount++;
                }
                case "undefer" -> deferred.remove(activityId);
                default -> throw new IllegalArgumentException("Unsupported action: " + step.action());
            }
        }

        List<PreferenceRule> addedPreferences = new ArrayList<>();
        Instant now = Instant.now();
        for (String rawRule : plan.newPreferences()) {
            if (preferences.size() >= MAX_PREFERENCES) break;
            String normalizedRule = normalize(rawRule);
            boolean exists = preferences.stream().anyMatch(p -> normalize(p.rule()).equals(normalizedRule));
            if (!exists) {
                PreferenceRule rule = new PreferenceRule("pref:" + UUID.randomUUID(), clip(rawRule, 200), now);
                preferences.add(0, rule);
                addedPreferences.add(rule);
            }
        }

        UserState next = new UserState(entities, decisions, users.redirects(), dismissed, preferences, deferred);
        commit(next);
        String undoToken = "undo:" + UUID.randomUUID();
        lastBatch = new UndoRecord(undoToken, before, next);
        return new BatchResult(undoToken, createdProjects, assignedCount, dismissedCount, deferredCount, skippedCount, addedPreferences);
    }

    public synchronized void undoBatch(String undoToken) {
        refresh(false);
        String token = required(undoToken, 128, "undoToken");
        if (lastBatch == null || !lastBatch.token().equals(token)) {
            throw new UndoConflictException("Undo token is no longer valid");
        }
        if (!users.equals(lastBatch.after())) {
            throw new UndoConflictException("Ontology was modified after this batch was applied");
        }
        UserState restore = lastBatch.before();
        commit(restore);
        lastBatch = null;
    }

    public synchronized WorkspaceView workspace() {
        refresh(false);
        Graph graph = graph();

        Map<String, List<String>> appsByActivity = new HashMap<>();
        Map<String, Assertion> acceptedProjectByActivity = new HashMap<>();
        Map<String, List<String>> candidatesByActivity = new HashMap<>();
        Map<String, String> goalByProject = new HashMap<>();

        for (Assertion a : graph.assertions.values()) {
            if ("uses".equals(a.predicate()) && "accepted".equals(a.status())) {
                Entity app = graph.entities.get(a.object());
                if (app != null) {
                    appsByActivity.computeIfAbsent(a.subject(), k -> new ArrayList<>()).add(app.name());
                }
            } else if ("relatedTo".equals(a.predicate())) {
                Entity subject = graph.entities.get(a.subject());
                Entity object = graph.entities.get(a.object());
                if (subject != null && "activity".equals(subject.type()) && object != null && "project".equals(object.type())) {
                    if ("accepted".equals(a.status())) {
                        Assertion existing = acceptedProjectByActivity.get(a.subject());
                        if (existing == null || "confirmed".equals(a.claimType())) {
                            acceptedProjectByActivity.put(a.subject(), a);
                        }
                    } else if ("candidate".equals(a.status())) {
                        candidatesByActivity.computeIfAbsent(a.subject(), k -> new ArrayList<>()).add(a.object());
                    }
                }
            } else if ("supports".equals(a.predicate()) && "accepted".equals(a.status())) {
                Entity goal = graph.entities.get(a.object());
                if (goal != null && "goal".equals(goal.type())) {
                    goalByProject.putIfAbsent(a.subject(), goal.name());
                }
            }
        }

        Map<String, Integer> countByProject = new HashMap<>();
        Map<String, Set<String>> daysByProject = new HashMap<>();
        List<WorkspaceActivity> activities = new ArrayList<>();
        int pendingCount = 0;
        int dismissedCount = 0;
        int deferredCount = 0;
        int highConfidenceInferredCount = 0;

        List<Entity> rawActivities = graph.entities.values().stream()
                .filter(e -> "activity".equals(e.type()))
                .sorted(Comparator.comparing(Entity::start, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Entity::name).thenComparing(Entity::id))
                .toList();

        for (Entity act : rawActivities) {
            boolean isDismissed = users.dismissedActivities().contains(act.id());
            boolean isDeferred = !isDismissed && users.deferredActivities().contains(act.id());
            Assertion accepted = (isDismissed || isDeferred) ? null : acceptedProjectByActivity.get(act.id());
            List<String> candidates = (isDismissed || isDeferred) ? List.of() : candidatesByActivity.getOrDefault(act.id(), List.of()).stream().distinct().sorted().toList();
            String status;
            String projectId = null;
            String projectName = null;
            if (isDismissed) {
                status = "dismissed";
                dismissedCount++;
            } else if (isDeferred) {
                status = "deferred";
                deferredCount++;
            } else if (accepted != null) {
                projectId = accepted.object();
                Entity proj = graph.entities.get(projectId);
                projectName = proj == null ? null : proj.name();
                status = "confirmed".equals(accepted.claimType()) ? "confirmed" : "inferred";
                if ("inferred".equals(status)) {
                    pendingCount++;
                    if (proj != null && candidates.isEmpty() && !rejected(act.id(), "relatedTo", proj.id())
                            && isHighConfidenceMatch(act, proj)) {
                        highConfidenceInferredCount++;
                    }
                }
                if (projectId != null) {
                    countByProject.merge(projectId, 1, Integer::sum);
                    if (act.start() != null) {
                        daysByProject.computeIfAbsent(projectId, k -> new HashSet<>())
                                .add(act.start().atZone(ZoneOffset.UTC).toLocalDate().toString());
                    }
                }
            } else if (!candidates.isEmpty()) {
                status = "candidate";
                pendingCount++;
            } else {
                status = "unclassified";
                pendingCount++;
            }
            List<String> apps = appsByActivity.getOrDefault(act.id(), List.of()).stream().distinct().sorted().toList();
            activities.add(new WorkspaceActivity(
                    act.id(), act.name(), act.description(), act.start(), act.end(),
                    act.attributes().getOrDefault("periodMeaning", PERIOD_MEANING),
                    apps, act.evidence(), status, projectId, projectName, candidates, isDismissed, isDeferred));
        }

        List<WorkspaceProject> projects = graph.entities.values().stream()
                .filter(e -> "project".equals(e.type()))
                .sorted(Comparator.comparingInt((Entity p) -> countByProject.getOrDefault(p.id(), 0)).reversed()
                        .thenComparing(Entity::name).thenComparing(Entity::id))
                .map(p -> new WorkspaceProject(
                        p.id(), p.name(), p.description(), p.aliases(), p.source(),
                        countByProject.getOrDefault(p.id(), 0),
                        daysByProject.getOrDefault(p.id(), Set.of()).size(),
                        goalByProject.getOrDefault(p.id(), "")))
                .toList();

        return new WorkspaceView(projects, activities, pendingCount, dismissedCount, deferredCount,
                highConfidenceInferredCount, users.preferences(), snapshot.coverage(), PERIOD_MEANING);
    }

    /** Offline preview of uniquely matched high-confidence inferred activities grouped by project. */
    public synchronized HighConfidencePreview previewHighConfidenceInferred() {
        refresh(false);
        Graph graph = graph();
        Map<String, List<WorkspaceActivity>> grouped = collectHighConfidenceByProject(graph);
        List<HighConfidenceGroup> groups = grouped.entrySet().stream()
                .map(entry -> {
                    Entity proj = graph.entities.get(entry.getKey());
                    List<WorkspaceActivity> items = entry.getValue();
                    List<WorkspaceActivity> samples = items.stream().limit(MAX_HIGH_CONF_SAMPLES).toList();
                    Set<String> matchedTerms = new LinkedHashSet<>();
                    Map<String, String> matchedById = new LinkedHashMap<>();
                    for (int i = 0; i < items.size(); i++) {
                        WorkspaceActivity item = items.get(i);
                        String rawText = item.title() + " " + (item.description() == null ? "" : item.description());
                        String term = proj == null ? null
                                : findHighConfidenceMatchedTerm(rawText, proj.name(), proj.aliases());
                        if (term != null && !term.isBlank()) {
                            matchedTerms.add(term);
                            if (i < samples.size()) {
                                matchedById.put(item.id(), term);
                            }
                        }
                    }
                    return new HighConfidenceGroup(entry.getKey(), proj == null ? entry.getKey() : proj.name(),
                            items.size(), samples, List.copyOf(matchedTerms), Map.copyOf(matchedById));
                })
                .sorted(Comparator.comparingInt(HighConfidenceGroup::totalCount).reversed()
                        .thenComparing(HighConfidenceGroup::projectName))
                .toList();
        int total = groups.stream().mapToInt(HighConfidenceGroup::totalCount).sum();
        return new HighConfidencePreview(total, groups);
    }

    /** Re-validates against the live graph and atomically confirms high-confidence inferred assignments. */
    public synchronized BatchResult confirmHighConfidenceInferred(Collection<String> projectIds) {
        refresh(false);
        Graph graph = graph();
        Set<String> filter = null;
        if (projectIds != null && !projectIds.isEmpty()) {
            filter = new HashSet<>();
            for (String raw : projectIds) {
                if (raw != null && !raw.isBlank()) filter.add(resolve(raw));
            }
        }
        Map<String, List<WorkspaceActivity>> grouped = collectHighConfidenceByProject(graph);
        List<ActivityDecision> decisions = new ArrayList<>();
        for (var entry : grouped.entrySet()) {
            if (filter != null && !filter.contains(entry.getKey())) continue;
            for (WorkspaceActivity item : entry.getValue()) {
                decisions.add(new ActivityDecision(item.id(), "assign", entry.getKey()));
            }
        }
        if (decisions.isEmpty()) {
            throw new IllegalArgumentException("No high-confidence inferred activities available to confirm");
        }
        return applyBatch(new BatchPlan(List.of(), List.of(), decisions, List.of()));
    }

    private Map<String, List<WorkspaceActivity>> collectHighConfidenceByProject(Graph graph) {
        Map<String, List<String>> appsByActivity = new HashMap<>();
        Map<String, Assertion> acceptedByActivity = new HashMap<>();
        Map<String, List<String>> candidatesByActivity = new HashMap<>();
        for (Assertion a : graph.assertions.values()) {
            if ("uses".equals(a.predicate()) && "accepted".equals(a.status())) {
                Entity app = graph.entities.get(a.object());
                if (app != null) appsByActivity.computeIfAbsent(a.subject(), k -> new ArrayList<>()).add(app.name());
            } else if ("relatedTo".equals(a.predicate())) {
                Entity s = graph.entities.get(a.subject()), o = graph.entities.get(a.object());
                if (s != null && "activity".equals(s.type()) && o != null && "project".equals(o.type())) {
                    if ("accepted".equals(a.status())) {
                        Assertion existing = acceptedByActivity.get(a.subject());
                        if (existing == null || "confirmed".equals(a.claimType())) acceptedByActivity.put(a.subject(), a);
                    } else if ("candidate".equals(a.status())) {
                        candidatesByActivity.computeIfAbsent(a.subject(), k -> new ArrayList<>()).add(a.object());
                    }
                }
            }
        }
        Map<String, List<WorkspaceActivity>> grouped = new LinkedHashMap<>();
        graph.entities.values().stream()
                .filter(e -> "activity".equals(e.type()))
                .sorted(Comparator.comparing(Entity::start, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Entity::name).thenComparing(Entity::id))
                .forEach(act -> {
                    if (users.dismissedActivities().contains(act.id()) || users.deferredActivities().contains(act.id())) return;
                    Assertion accepted = acceptedByActivity.get(act.id());
                    if (accepted == null || "confirmed".equals(accepted.claimType())) return;
                    if (!candidatesByActivity.getOrDefault(act.id(), List.of()).isEmpty()) return;
                    String pid = accepted.object();
                    if (rejected(act.id(), "relatedTo", pid)) return;
                    Entity proj = graph.entities.get(pid);
                    if (proj == null || !isHighConfidenceMatch(act, proj)) return;
                    List<String> apps = appsByActivity.getOrDefault(act.id(), List.of()).stream().distinct().sorted().toList();
                    grouped.computeIfAbsent(pid, k -> new ArrayList<>()).add(new WorkspaceActivity(
                            act.id(), act.name(), act.description(), act.start(), act.end(),
                            act.attributes().getOrDefault("periodMeaning", PERIOD_MEANING),
                            apps, act.evidence(), "inferred", pid, proj.name(), List.of(), false, false));
                });
        return grouped;
    }

    /** Returns the first high-confidence project name or alias matched by the activity, or null if none. */
    public static String findHighConfidenceMatchedTerm(Entity activity, Entity project) {
        if (activity == null || project == null) return null;
        if ("memory".equals(project.source())
                && project.name().codePointCount(0, project.name().length()) > MAX_MEMORY_PROJECT_NAME_CHARS) {
            return null;
        }
        return findHighConfidenceMatchedTerm(activity.name() + " " + activity.description(), project.name(), project.aliases());
    }

    /** Returns the first display term (project name or alias) satisfying high-confidence match, or null. */
    public static String findHighConfidenceMatchedTerm(String rawText, String projectName, List<String> aliases) {
        String text = normalize(rawText);
        if (text.isEmpty()) return null;
        Set<String> seen = new HashSet<>();
        List<String> candidates = new ArrayList<>();
        if (projectName != null) candidates.add(projectName);
        if (aliases != null) candidates.addAll(aliases);
        for (String rawTerm : candidates) {
            if (!Ontology.isHighConfidenceAlias(rawTerm)) continue;
            String normalized = normalize(rawTerm);
            if (!seen.add(normalized)) continue;
            if (matchesNormalized(text, normalized)) {
                return rawTerm.strip();
            }
        }
        return null;
    }

    /** Checks whether an activity matches a project via a high-confidence name or alias (safe length threshold). */
    public static boolean isHighConfidenceMatch(Entity activity, Entity project) {
        return findHighConfidenceMatchedTerm(activity, project) != null;
    }

    /** Text-level high-confidence alias matcher shared by batch fan-out and offline confirmation. */
    public static boolean isHighConfidenceTextMatch(String rawText, String projectName, List<String> aliases) {
        return findHighConfidenceMatchedTerm(rawText, projectName, aliases) != null;
    }

    public synchronized Page<Entity> search(String query, String type, String relatedTo, boolean unclassified,
                                             String start, String end, int offset, int limit) {
        refresh(false);
        validatePage(offset, limit);
        bounded(query, 300, "query");
        if (type != null && !type.isBlank() && !TYPES.contains(type)) throw new IllegalArgumentException("Invalid entity type");
        Instant[] period = period(start, end);
        Graph graph = graph();
        String target = relatedTo == null || relatedTo.isBlank() ? null : resolve(relatedTo);
        if (target != null && !graph.entities.containsKey(target)) throw new IllegalArgumentException("Entity not found");
        Set<String> related = new HashSet<>();
        if (target != null) for (Assertion a : graph.assertions.values()) {
            if (!a.status().equals("accepted")) continue;
            if (a.object().equals(target)) related.add(a.subject());
            if (a.subject().equals(target)) related.add(a.object());
        }
        String normalized = normalize(query);
        List<Entity> result = graph.entities.values().stream()
                .filter(e -> type == null || type.isBlank() || type.equals(e.type()))
                .filter(e -> normalized.isBlank() || normalize(e.name() + " " + String.join(" ", e.aliases())).contains(normalized))
                .filter(e -> target == null || related.contains(e.id()))
                .filter(e -> !unclassified || (e.type().equals("activity") && Set.of("unclassified", "ambiguous").contains(classification(graph, e.id()))))
                .filter(e -> overlaps(e.start(), e.end(), period))
                .sorted(Comparator.comparing(Entity::start, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(Entity::name).thenComparing(Entity::id)).toList();
        return page(result, offset, limit);
    }

    public synchronized Detail detail(String id, String start, String end, int offset, int limit) {
        refresh(false);
        validatePage(offset, limit);
        Instant[] period = period(start, end);
        id = resolve(id);
        Graph graph = graph();
        Entity entity = graph.entities.get(id);
        if (entity == null) throw new IllegalArgumentException("Entity not found");
        String requested = id;
        List<Relation> relations = graph.assertions.values().stream()
                .filter(a -> a.subject().equals(requested) || a.object().equals(requested))
                .filter(a -> overlaps(a.start(), a.end(), period))
                .sorted(Comparator.comparing(Assertion::start, Comparator.nullsLast(Comparator.reverseOrder())).thenComparing(Assertion::key))
                .map(a -> new Relation(a, graph.entities.get(a.subject().equals(requested) ? a.object() : a.subject()))).toList();
        List<String> candidates = graph.assertions.values().stream().filter(a -> a.subject().equals(requested)
                && a.predicate().equals("relatedTo") && a.status().equals("candidate")).map(Assertion::object).sorted().toList();
        return new Detail(entity, page(relations, offset, limit), classification(graph, id), candidates);
    }

    private String classification(Graph graph, String id) {
        if (!graph.entities.get(id).type().equals("activity")) return "not-applicable";
        if (users.dismissedActivities().contains(id)) return "dismissed";
        if (users.deferredActivities().contains(id)) return "deferred";
        List<Assertion> matches = graph.assertions.values().stream().filter(a -> a.subject().equals(id) && a.predicate().equals("relatedTo")).toList();
        if (matches.stream().anyMatch(a -> a.status().equals("accepted"))) return "assigned";
        return matches.isEmpty() ? "unclassified" : "ambiguous";
    }

    private Graph graph() {
        if (cachedGraph != null) return cachedGraph;
        Map<String, Entity> entities = new LinkedHashMap<>();
        snapshot.entities().forEach(e -> entities.put(e.id(), e));
        entities.putAll(users.entities());
        Map<String, Assertion> assertions = new LinkedHashMap<>();
        for (Assertion a : snapshot.assertions()) {
            validateRelation(entities.get(a.subject()), a.predicate(), entities.get(a.object()));
            assertions.put(a.key(), a);
        }
        List<Entity> projects = entities.values().stream().filter(e -> e.type().equals("project")).toList();
        List<Entity> topics = entities.values().stream().filter(e -> e.type().equals("topic")).toList();
        for (Entity activity : entities.values()) {
            if (!activity.type().equals("activity")) continue;
            boolean isDismissed = users.dismissedActivities().contains(activity.id());
            boolean isDeferred = users.deferredActivities().contains(activity.id());
            boolean overridden = users.decisions().values().stream().anyMatch(d -> d.subject().equals(activity.id())
                    && d.predicate().equals("relatedTo") && d.action().equals("confirm") && entities.containsKey(d.object()));
            if (!isDismissed && !isDeferred && !overridden) {
                List<Entity> matches = projects.stream().filter(p -> matches(activity, p))
                        .filter(p -> !rejected(activity.id(), "relatedTo", p.id())).toList();
                for (Entity project : matches) putAutomatic(assertions, activity, "relatedTo", project, matches.size() == 1 ? "accepted" : "candidate");
            }
            for (Entity topic : topics) if (matches(activity, topic)) putAutomatic(assertions, activity, "about", topic, "accepted");
        }
        for (Decision d : users.decisions().values()) {
            Entity subject = entities.get(d.subject()), object = entities.get(d.object());
            if (subject == null || object == null) continue;
            validateRelation(subject, d.predicate(), object);
            if (d.action().equals("reject")) assertions.remove(d.key());
            else if (!users.dismissedActivities().contains(d.subject()) && !users.deferredActivities().contains(d.subject())) {
                assertions.put(d.key(), new Assertion(d.subject(), d.predicate(), d.object(), "confirmed", "manual", "accepted",
                        subject.start(), subject.end(), List.of(new Evidence("user:" + d.key(), "", true))));
            }
        }
        cachedGraph = new Graph(entities, assertions);
        return cachedGraph;
    }
    /** Returns true if the user explicitly rejected this activity-to-project relation. */
    public synchronized boolean isRejected(String activityId, String projectId) {
        if (activityId == null || projectId == null) return false;
        refresh(false);
        return rejected(resolve(activityId), "relatedTo", resolve(projectId));
    }

    private boolean rejected(String subject, String predicate, String object) {
        Decision d = users.decisions().get(relationKey(subject, predicate, object));
        return d != null && d.action().equals("reject");
    }
    private void putAutomatic(Map<String, Assertion> assertions, Entity activity, String predicate, Entity target, String status) {
        Assertion a = new Assertion(activity.id(), predicate, target.id(), "inferred", "alias-rule", status,
                activity.start(), activity.end(), activity.evidence());
        assertions.put(a.key(), a);
    }
    static boolean matches(Entity activity, Entity target) {
        String text = normalize(activity.name() + " " + activity.description());
        return Stream.concat(Stream.of(target.name()), target.aliases().stream()).map(Ontology::normalize)
                .filter(alias -> !alias.isBlank()).anyMatch(alias -> matchesNormalized(text, alias));
    }
    private static boolean matchesNormalized(String text, String alias) {
        // Latin/digit boundaries avoid Java matching JavaScript; CJK phrases remain matchable in prose.
        String left = isLatinWord(alias.codePointAt(0)) ? "(?<![\\p{IsLatin}\\p{N}_])" : "";
        String right = isLatinWord(alias.codePointBefore(alias.length())) ? "(?![\\p{IsLatin}\\p{N}_])" : "";
        return Pattern.compile(left + Pattern.quote(alias) + right).matcher(text).find();
    }
    private static boolean isLatinWord(int cp) { return Character.isDigit(cp) || cp == '_' || Character.UnicodeScript.of(cp) == Character.UnicodeScript.LATIN; }
    private void commit(UserState next) { store.saveUsers(next); users = next; cachedGraph = null; }
    private String resolve(String id) {
        required(id, 256, "id");
        Set<String> seen = new HashSet<>();
        while (users.redirects().containsKey(id)) {
            if (!seen.add(id)) throw new IllegalStateException("Invalid entity redirects");
            id = users.redirects().get(id);
        }
        return id;
    }
    private <T> Page<T> page(List<T> rows, int offset, int limit) {
        int from = Math.min(offset, rows.size()), to = (int) Math.min((long) from + limit, rows.size());
        return new Page<>(List.copyOf(rows.subList(from, to)), offset, limit, rows.size(), to < rows.size(), snapshot.coverage());
    }
    private static void validatePage(int offset, int limit) {
        if (offset < 0 || offset > 1000000 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid pagination");
    }
    private static Instant[] period(String start, String end) {
        try {
            Instant from = start == null || start.isBlank() ? null : Instant.parse(start);
            Instant to = end == null || end.isBlank() ? null : Instant.parse(end);
            if (from != null && to != null && !from.isBefore(to)) throw new IllegalArgumentException("Invalid time range");
            return new Instant[]{from, to};
        } catch (java.time.format.DateTimeParseException e) { throw new IllegalArgumentException("Expected ISO-8601 time with offset"); }
    }
    private static boolean overlaps(Instant start, Instant end, Instant[] query) {
        if (query[0] == null && query[1] == null) return true;
        return start != null && (query[0] == null || end.isAfter(query[0])) && (query[1] == null || start.isBefore(query[1]));
    }
    private record Graph(Map<String, Entity> entities, Map<String, Assertion> assertions) {}
    @Override public synchronized void close() { if (!closed) { closed = true; store.close(); } }
}
