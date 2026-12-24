package dev.atscript.workflow;

import java.util.List;

/** What a client gets: JSON, and cookies. */
public record WorkflowAnswer(Object body, List<WorkflowCookie> cookies) {}
