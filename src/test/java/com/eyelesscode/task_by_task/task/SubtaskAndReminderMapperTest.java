package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eyelesscode.task_by_task.task.dto.CreateTaskRequest;
import com.eyelesscode.task_by_task.task.dto.ReminderResponse;
import com.eyelesscode.task_by_task.task.dto.SubtaskResponse;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class SubtaskAndReminderMapperTest {

    private static final ZoneId BOGOTA = ZoneId.of("America/Bogota");
    private static final Instant CREATED_AT = Instant.parse("2027-01-01T10:00:00Z");
    private static final Instant UPDATED_AT = Instant.parse("2027-01-01T11:00:00Z");
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    @DisplayName("SubtaskMapper mapea todos los campos correctamente")
    void shouldMapSubtaskToResponse() {
        Task task =
                new Task(
                        null, null, "Padre", null, false, null, null, null, CREATED_AT, UPDATED_AT);
        task.setId(42L);
        Subtask subtask = new Subtask(task, "Paso 1", true, CREATED_AT, UPDATED_AT);
        subtask.setId(101L);

        SubtaskResponse response = SubtaskMapper.toResponse(subtask);

        assertThat(response.id()).isEqualTo(101L);
        assertThat(response.taskId()).isEqualTo(42L);
        assertThat(response.title()).isEqualTo("Paso 1");
        assertThat(response.completed()).isTrue();
        assertThat(response.createdAt()).isEqualTo(CREATED_AT);
        assertThat(response.updatedAt()).isEqualTo(UPDATED_AT);
    }

    @Test
    @DisplayName("SubtaskMapper rechaza subtarea nula")
    void shouldRejectNullSubtask() {
        assertThatThrownBy(() -> SubtaskMapper.toResponse(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("TaskReminderMapper calcula triggerAt según la zona horaria del usuario")
    void shouldMapReminderToResponseWithComputedTriggerAt() {
        LocalDate dueDate = LocalDate.of(2027, 1, 10);
        LocalTime dueTime = LocalTime.of(15, 0);
        Task task =
                new Task(
                        null,
                        null,
                        "Padre",
                        null,
                        false,
                        null,
                        dueDate,
                        dueTime,
                        CREATED_AT,
                        UPDATED_AT);
        task.setId(42L);
        TaskReminder reminder = new TaskReminder(task, ReminderOffset.MINUTES_30, CREATED_AT);
        reminder.setId(201L);

        ReminderResponse response =
                TaskReminderMapper.toResponse(reminder, dueDate, dueTime, BOGOTA);

        assertThat(response.id()).isEqualTo(201L);
        assertThat(response.taskId()).isEqualTo(42L);
        assertThat(response.offset()).isEqualTo(ReminderOffset.MINUTES_30);
        assertThat(response.triggerAt())
                .isEqualTo(
                        ReminderOffset.MINUTES_30.calculateTriggerInstant(
                                dueDate, dueTime, BOGOTA));
        assertThat(response.createdAt()).isEqualTo(CREATED_AT);
    }

    @Test
    @DisplayName("TaskReminderMapper rechaza argumentos nulos")
    void shouldRejectNullReminderArguments() {
        LocalDate dueDate = LocalDate.of(2027, 1, 10);
        LocalTime dueTime = LocalTime.of(15, 0);
        Task task =
                new Task(
                        null,
                        null,
                        "Padre",
                        null,
                        false,
                        null,
                        dueDate,
                        dueTime,
                        CREATED_AT,
                        UPDATED_AT);
        TaskReminder reminder = new TaskReminder(task, ReminderOffset.HOURS_1, CREATED_AT);

        assertThatThrownBy(() -> TaskReminderMapper.toResponse(null, dueDate, dueTime, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TaskReminderMapper.toResponse(reminder, null, dueTime, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TaskReminderMapper.toResponse(reminder, dueDate, null, BOGOTA))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TaskReminderMapper.toResponse(reminder, dueDate, dueTime, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName(
            "CreateTaskRequest recorta subtareas y acepta listas nulas o duplicados en reminders")
    void shouldTrimSubtasksAndAllowDuplicatesInReminders() {
        List<ReminderOffset> rawReminders =
                List.of(
                        ReminderOffset.MINUTES_15,
                        ReminderOffset.MINUTES_15,
                        ReminderOffset.MINUTES_30,
                        ReminderOffset.HOURS_1,
                        ReminderOffset.HOURS_6,
                        ReminderOffset.DAYS_1);
        CreateTaskRequest request =
                new CreateTaskRequest(
                        "Tarea",
                        null,
                        LocalDate.of(2027, 1, 10),
                        LocalTime.of(15, 0),
                        null,
                        List.of("  Paso 1  ", "Paso 2"),
                        rawReminders);

        assertThat(request.subtasks()).containsExactly("Paso 1", "Paso 2");
        assertThat(request.reminders()).hasSize(6);
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    @DisplayName(
            "CreateTaskRequest valida máximo 25 subtareas y elementos no vacíos <= 50 caracteres")
    void shouldValidateSubtasksConstraintsOnCreateTaskRequest() {
        List<String> twentySix = new ArrayList<>();
        for (int i = 0; i < 26; i++) {
            twentySix.add("S" + i);
        }
        CreateTaskRequest tooMany =
                new CreateTaskRequest("Tarea", null, null, null, null, twentySix, null);
        Set<ConstraintViolation<CreateTaskRequest>> tooManyViolations = validator.validate(tooMany);
        assertThat(tooManyViolations)
                .anyMatch(v -> v.getMessage().equals(SubtaskTitleRules.MAX_COUNT_MESSAGE));

        CreateTaskRequest blankAndLong =
                new CreateTaskRequest(
                        "Tarea", null, null, null, null, List.of("   ", "a".repeat(51)), null);
        Set<ConstraintViolation<CreateTaskRequest>> itemViolations =
                validator.validate(blankAndLong);
        assertThat(itemViolations).hasSize(2);

        CreateTaskRequest nullSubtaskAndNullReminder =
                new CreateTaskRequest(
                        "Tarea",
                        null,
                        LocalDate.of(2027, 1, 10),
                        LocalTime.of(15, 0),
                        null,
                        Collections.singletonList(null),
                        Collections.singletonList(null));
        Set<ConstraintViolation<CreateTaskRequest>> nullViolations =
                validator.validate(nullSubtaskAndNullReminder);
        assertThat(nullViolations).hasSize(2);
    }
}
