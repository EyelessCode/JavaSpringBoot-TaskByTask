package com.eyelesscode.task_by_task.task.dto;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;

/** Jackson 3 deserializer for {@link UpdateTaskAssigneeRequest}. */
public class UpdateTaskAssigneeRequestDeserializer
        extends ValueDeserializer<UpdateTaskAssigneeRequest> {

    @Override
    public UpdateTaskAssigneeRequest deserialize(JsonParser p, DeserializationContext ctxt) {
        JsonNode root = ctxt.readTree(p);
        if (root == null || !root.isObject()) {
            return ctxt.reportInputMismatch(
                    UpdateTaskAssigneeRequest.class,
                    "El cuerpo de la solicitud debe ser un objeto JSON");
        }
        JsonNode node = root.get("assignedUserId");
        if (node == null) {
            return new UpdateTaskAssigneeRequest(PatchField.omitted());
        }
        if (node.isNull()) {
            return new UpdateTaskAssigneeRequest(PatchField.of(null));
        }
        if (!node.isIntegralNumber()) {
            return ctxt.reportInputMismatch(
                    UpdateTaskAssigneeRequest.class,
                    "El identificador del usuario asignado debe ser un número entero");
        }
        long id = node.longValue();
        if (id <= 0) {
            return ctxt.reportInputMismatch(
                    UpdateTaskAssigneeRequest.class,
                    "El identificador del usuario asignado debe ser un número entero positivo");
        }
        return new UpdateTaskAssigneeRequest(PatchField.of(id));
    }
}
