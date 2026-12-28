package com.eyelesscode.task_by_task.task;

/** Shared subtask validation rules (RF-18, Appendix B). */
public final class SubtaskTitleRules {

    public static final int MIN_LENGTH = 1;
    public static final int MAX_LENGTH = 50;
    public static final int MAX_SUBTASKS_PER_TASK = 25;

    public static final String REQUIRED_MESSAGE = "El título de la subtarea es obligatorio";
    public static final String LENGTH_MESSAGE =
            "El título de la subtarea debe tener entre 1 y 50 caracteres";
    public static final String MAX_COUNT_MESSAGE = "Una tarea no puede tener más de 25 subtareas.";

    private SubtaskTitleRules() {}
}
