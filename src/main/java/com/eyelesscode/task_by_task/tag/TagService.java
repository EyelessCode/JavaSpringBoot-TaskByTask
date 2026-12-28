package com.eyelesscode.task_by_task.tag;

import com.eyelesscode.task_by_task.group.Group;
import com.eyelesscode.task_by_task.group.GroupAccessContext;
import com.eyelesscode.task_by_task.group.GroupAuthorizationService;
import com.eyelesscode.task_by_task.shared.error.BadRequestException;
import com.eyelesscode.task_by_task.shared.error.ResourceNotFoundException;
import com.eyelesscode.task_by_task.shared.notification.CollaborationNotificationPort;
import com.eyelesscode.task_by_task.shared.pagination.KeysetCursor;
import com.eyelesscode.task_by_task.shared.pagination.KeysetCursorCodec;
import com.eyelesscode.task_by_task.shared.pagination.KeysetPage;
import com.eyelesscode.task_by_task.shared.pagination.SqlLikePattern;
import com.eyelesscode.task_by_task.shared.security.SecurityUtils;
import com.eyelesscode.task_by_task.shared.time.DateTimeProvider;
import com.eyelesscode.task_by_task.tag.dto.CreateTagRequest;
import com.eyelesscode.task_by_task.tag.dto.TagResponse;
import com.eyelesscode.task_by_task.user.User;
import com.eyelesscode.task_by_task.user.UserRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TagService {

    private static final int MIN_PAGE_LIMIT = 1;
    private static final int MAX_PAGE_LIMIT = 50;

    private final TagRepository tagRepository;
    private final GroupAuthorizationService groupAuthorizationService;
    private final CollaborationNotificationPort collaborationNotificationPort;
    private final UserRepository userRepository;
    private final KeysetCursorCodec keysetCursorCodec;
    private final DateTimeProvider dateTimeProvider;
    private final JdbcTemplate jdbcTemplate;

    public TagService(
            TagRepository tagRepository,
            GroupAuthorizationService groupAuthorizationService,
            CollaborationNotificationPort collaborationNotificationPort,
            UserRepository userRepository,
            KeysetCursorCodec keysetCursorCodec,
            DateTimeProvider dateTimeProvider,
            JdbcTemplate jdbcTemplate) {
        this.tagRepository = tagRepository;
        this.groupAuthorizationService = groupAuthorizationService;
        this.collaborationNotificationPort = collaborationNotificationPort;
        this.userRepository = userRepository;
        this.keysetCursorCodec = keysetCursorCodec;
        this.dateTimeProvider = dateTimeProvider;
        this.jdbcTemplate = jdbcTemplate;
    }

    public record TagResolution(Tag tag, boolean created) {}

    public record TagCreationResult(TagResponse response, boolean created) {}

    @Transactional(readOnly = true)
    public KeysetPage<TagResponse> listGroupTags(
            Long groupId, String query, String cursor, int limit) {
        if (limit < MIN_PAGE_LIMIT || limit > MAX_PAGE_LIMIT) {
            throw new BadRequestException("El límite de paginación debe estar entre 1 y 50");
        }

        Group group =
                groupAuthorizationService
                        .requireMember(groupId, SecurityUtils.getCurrentUserId())
                        .group();
        Pageable pageable = PageRequest.of(0, limit + 1);
        String trimmedQuery = query != null ? query.trim() : "";

        KeysetCursor.TagCursor decoded =
                cursor != null ? keysetCursorCodec.decodeTagCursor(cursor) : null;

        List<Tag> tags;
        if (trimmedQuery.isEmpty()) {
            if (decoded == null) {
                tags = tagRepository.findFirstPageByGroupId(group.getId(), pageable);
            } else {
                tags =
                        tagRepository.findNextPageByGroupId(
                                group.getId(), decoded.name(), decoded.id(), pageable);
            }
        } else {
            String prefixPattern = SqlLikePattern.startsWithIgnoreCase(trimmedQuery);
            if (decoded == null) {
                tags =
                        tagRepository.findFirstPageByGroupIdAndPrefix(
                                group.getId(), prefixPattern, pageable);
            } else {
                tags =
                        tagRepository.findNextPageByGroupIdAndPrefix(
                                group.getId(),
                                prefixPattern,
                                decoded.name(),
                                decoded.id(),
                                pageable);
            }
        }

        List<TagResponse> responses = tags.stream().map(TagMapper::toResponse).toList();
        String nextCursor = null;
        if (responses.size() > limit) {
            TagResponse last = responses.get(limit - 1);
            nextCursor = keysetCursorCodec.encodeTagCursor(last.name(), last.id());
        }

        return KeysetPage.of(responses, limit, nextCursor);
    }

    @Transactional
    public TagCreationResult createOrReuseTag(Long groupId, CreateTagRequest request) {
        Group group =
                groupAuthorizationService
                        .requireManagerOrCreator(groupId, SecurityUtils.getCurrentUserId())
                        .group();
        Instant now = dateTimeProvider.now().truncatedTo(ChronoUnit.MICROS);
        TagResolution resolution = resolveOrCreateTag(group, request.name(), now);
        return new TagCreationResult(TagMapper.toResponse(resolution.tag()), resolution.created());
    }

    @Transactional
    public TagResolution resolveOrCreateTag(Group group, String trimmedName, Instant now) {
        Optional<Tag> existing =
                tagRepository.findByGroupIdAndNormalizedName(group.getId(), trimmedName);
        if (existing.isPresent()) {
            return new TagResolution(existing.get(), false);
        }

        Instant truncatedNow = now.truncatedTo(ChronoUnit.MICROS);
        List<Long> insertedIds =
                jdbcTemplate.queryForList(
                        "INSERT INTO tags (group_id, name, created_at) VALUES (?, ?, ?) "
                                + "ON CONFLICT (group_id, TRIM(LOWER(name))) DO NOTHING "
                                + "RETURNING id",
                        Long.class,
                        group.getId(),
                        trimmedName,
                        Timestamp.from(truncatedNow));

        if (!insertedIds.isEmpty()) {
            Tag created = tagRepository.findById(insertedIds.getFirst()).orElseThrow();
            return new TagResolution(created, true);
        }

        Tag winner =
                tagRepository
                        .findByGroupIdAndNormalizedName(group.getId(), trimmedName)
                        .orElseThrow();
        return new TagResolution(winner, false);
    }

    @Transactional
    public List<Tag> resolveOrCreateTags(Group group, List<String> rawTrimmedTags, Instant now) {
        List<String> uniqueNames = TagNameRules.deduplicatePreservingFirstCase(rawTrimmedTags);
        List<Tag> resolved = new ArrayList<>(uniqueNames.size());
        for (String tagName : uniqueNames) {
            resolved.add(resolveOrCreateTag(group, tagName, now).tag());
        }
        return resolved;
    }

    @Transactional
    public void deleteGroupTag(Long groupId, Long tagId) {
        Long userId = SecurityUtils.getCurrentUserId();
        GroupAccessContext ctx = groupAuthorizationService.requireManagerOrCreator(groupId, userId);

        Tag tag =
                tagRepository
                        .findByIdWithGroupAndCreator(tagId)
                        .orElseThrow(() -> new ResourceNotFoundException("Etiqueta no encontrada"));

        if (!tag.getGroup().getId().equals(groupId)) {
            groupAuthorizationService.requireManagerOrCreator(tag.getGroup().getId(), userId);
            throw new ResourceNotFoundException("Etiqueta no encontrada");
        }

        record AffectedTask(Long taskId, String title, Long assignedUserId) {}
        List<AffectedTask> affectedTasks =
                ctx.isShared()
                        ? jdbcTemplate.query(
                                """
                                SELECT t.id, t.title, t.assigned_user_id
                                FROM tasks t
                                JOIN task_tags tt ON tt.task_id = t.id
                                WHERE tt.tag_id = ? AND t.assigned_user_id IS NOT NULL
                                  AND t.assigned_user_id <> ?
                                """,
                                (rs, i) ->
                                        new AffectedTask(
                                                rs.getLong("id"),
                                                rs.getString("title"),
                                                rs.getLong("assigned_user_id")),
                                tagId,
                                userId)
                        : List.of();

        tagRepository.delete(tag);
        tagRepository.flush();

        if (!affectedTasks.isEmpty()) {
            String actorName =
                    userRepository.findById(userId).map(User::getDisplayName).orElse("Un miembro");
            String groupName = ctx.group().getName();
            for (AffectedTask affected : affectedTasks) {
                collaborationNotificationPort.notifyTaskUpdated(
                        affected.assignedUserId(),
                        groupId,
                        affected.taskId(),
                        actorName,
                        affected.title(),
                        groupName);
            }
        }
    }
}
