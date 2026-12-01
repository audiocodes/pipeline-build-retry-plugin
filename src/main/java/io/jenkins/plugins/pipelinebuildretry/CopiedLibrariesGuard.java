package io.jenkins.plugins.pipelinebuildretry;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Action;
import hudson.model.InvisibleAction;
import hudson.model.Queue;
import hudson.model.TaskListener;
import hudson.model.listeners.RunListener;
import hudson.model.queue.QueueListener;
import io.jenkins.plugins.pipelinebuildretry.core.RetryDecision;
import io.jenkins.plugins.pipelinebuildretry.evidence.ClassNames;
import java.util.List;
import java.util.logging.Logger;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/** Removes a library record copied onto a queued build, so the copy loads its libraries itself. */
@Restricted(NoExternalUse.class)
public final class CopiedLibrariesGuard {

    static final String REMOVED_LINE = RetryDecision.LOG_PREFIX
            + "removed the library record copied from an earlier build, so the libraries load again";

    private static final Logger LOGGER = Logger.getLogger(CopiedLibrariesGuard.class.getName());

    private CopiedLibrariesGuard() {}

    /** Marks a build whose copied library record was removed while it waited in the queue. */
    public static final class RemovedAction extends InvisibleAction {}

    /** Strips the record when a copy of a buildRetry job enters the queue. */
    @Extension
    @Restricted(NoExternalUse.class)
    public static final class Queued extends QueueListener {

        @Override
        public void onEnterWaiting(Queue.WaitingItem wi) {
            if (!(wi.task instanceof WorkflowJob job)) {
                return;
            }
            boolean on = job.getProperty(BuildRetryJobProperty.class) != null
                    && BuildRetryGlobalConfiguration.get().isEnabled();
            // Read before the markers go: finding the source needs the copied CopyOfAction.
            WorkflowRun source = on ? DuplicateCopyGuard.sourceOf(job, wi.getAllActions()) : null;
            // A copy brings the earlier build's markers too; they describe that build, not this one.
            wi.getActions(RemovedAction.class).forEach(wi::removeAction);
            wi.getActions(DuplicateCopyGuard.RefusedAction.class).forEach(wi::removeAction);
            wi.getActions(DuplicateCopyGuard.CopyOfAction.class).forEach(wi::removeAction);
            if (!on) {
                return;
            }
            if (source != null) {
                wi.addAction(new DuplicateCopyGuard.CopyOfAction(source.getNumber()));
            }
            // A queue item never carries this legitimately: only a run that already loaded its libraries does.
            List<? extends Action> copied = wi.getAllActions().stream()
                    .filter(a -> ClassNames.isA(a, ClassNames.LIBRARIES_ACTION))
                    .toList();
            if (copied.isEmpty()) {
                return;
            }
            copied.forEach(wi::removeAction);
            wi.addAction(new RemovedAction());
            LOGGER.info(() -> job.getFullName() + ": removed a library record copied onto queue item " + wi.getId());
        }
    }

    /** Says so in the build's log. */
    @Extension
    @Restricted(NoExternalUse.class)
    public static final class Started extends RunListener<WorkflowRun> {

        @Override
        public void onStarted(WorkflowRun run, @NonNull TaskListener listener) {
            if (run.getAction(RemovedAction.class) != null) {
                listener.getLogger().println(REMOVED_LINE);
            }
        }
    }
}
