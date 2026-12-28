package com.eyelesscode.task_by_task.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eyelesscode.task_by_task.task.dto.UpdateTaskAssigneeRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;

class UpdateTaskAssigneeRequestDeserializerTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    @DisplayName("Distingue {} (omitido) de null (desasignar) y de ID entero positivo")
    void distinguishesOmittedNullAndPositiveId() {
        UpdateTaskAssigneeRequest omitted =
                objectMapper.readValue("{}", UpdateTaskAssigneeRequest.class);
        assertThat(omitted.assignedUserId().present()).isFalse();

        UpdateTaskAssigneeRequest explicitNull =
                objectMapper.readValue(
                        "{\"assignedUserId\": null}", UpdateTaskAssigneeRequest.class);
        assertThat(explicitNull.assignedUserId().present()).isTrue();
        assertThat(explicitNull.assignedUserId().value()).isNull();

        UpdateTaskAssigneeRequest assigned =
                objectMapper.readValue(
                        "{\"assignedUserId\": 42, \"extra\": \"ignored\"}",
                        UpdateTaskAssigneeRequest.class);
        assertThat(assigned.assignedUserId().present()).isTrue();
        assertThat(assigned.assignedUserId().value()).isEqualTo(42L);
    }

    @Test
    @DisplayName("Rechaza tipos inválidos, cero o negativos y JSON no objeto")
    void rejectsInvalidTypesNonPositiveAndNonObject() {
        assertThatThrownBy(
                        () ->
                                objectMapper.readValue(
                                        "{\"assignedUserId\": \"42\"}",
                                        UpdateTaskAssigneeRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(
                        () ->
                                objectMapper.readValue(
                                        "{\"assignedUserId\": 0}", UpdateTaskAssigneeRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(
                        () ->
                                objectMapper.readValue(
                                        "{\"assignedUserId\": -5}",
                                        UpdateTaskAssigneeRequest.class))
                .isInstanceOf(MismatchedInputException.class);
        assertThatThrownBy(() -> objectMapper.readValue("[]", UpdateTaskAssigneeRequest.class))
                .isInstanceOf(MismatchedInputException.class);
    }
}
