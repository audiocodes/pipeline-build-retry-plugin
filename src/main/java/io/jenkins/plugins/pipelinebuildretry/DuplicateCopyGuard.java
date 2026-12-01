package io.jenkins.plugins.pipelinebuildretry;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Action;
import hudson.model.CauseAction;
import hudson.model.InvisibleAction;
import hudson.model.ParametersAction;
import hudson.model.Queue;
import hudson.model.TaskListener;
import hudson.model.listeners.RunListener;
import io.jenkins.plugins.pipelinebuildretry.core.RetryDecision;
import java.io.IOException;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import jenkins.model.Jenkins;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.kohsuke.accmod.Restricted;
import org.kohsuke.accmod.restrictions.NoExternalUse;

/** Refuses a further copy of one build while another plugin's first copy waits, runs or has run. */
@Restricted(NoExternalUse.class)
public final class DuplicateCopyGuard {

    static final String REFUSED_LINE =
            RetryDecision.LOG_PREFIX + "another plugin queued this build more than once; duplicate copies refused: ";
    static final String REFUSED_LATER_LINE = RetryDecision.LOG_PREFIX
            + "another plugin queued the build this one copies again; that duplicate copy was refused";

    static final int BUILDS_CHECKED = 10;

    private static final Logger LOGGER = Logger.getLogger(DuplicateCopyGuard.class.getName());

    private DuplicateCopyGuard() {}

    /** Counts the copies refused in favour of this queue item. */
    public static final class RefusedAction extends InvisibleAction {
        private int count;

        int getCount() {
            return count;
        }

        synchronized void add() {
            count++;
        }
    }

    /** Marks a copy with the number of the build it was copied from. */
    public static final class CopyOfAction extends InvisibleAction {
        private final int source;

        CopyOfAction(int source) {
            this.source = source;
        }

        int getSource() {
            return source;
        }
    }

    /** The build these actions were copied from: the newest one sharing their cause or parameter objects. */
    static WorkflowRun sourceOf(WorkflowJob job, List<? extends Action> actions) {
        List<Action> own = ownObjects(actions);
        if (own.isEmpty()) {
            return null;
        }
        WorkflowRun b = job.getLastBuild();
        for (int i = 0; b != null && i < BUILDS_CHECKED; i++, b = b.getPreviousBuild()) {
            if (!sharesAny(b.getAllActions(), own)) {
                continue;
            }
            CopyOfAction marker = b.getAction(CopyOfAction.class);
            // A copy of b carries b's own marker; without it, these actions came from an older build.
            if (marker != null && actions.stream().noneMatch(a -> a == marker)) {
                continue;
            }
            return b;
        }
        return null;
    }

    private static List<Action> ownObjects(List<? extends Action> actions) {
        return actions.stream()
                .filter(a -> a instanceof CauseAction || a instanceof ParametersAction)
                .map(a -> (Action) a)
                .toList();
    }

    private static boolean sharesAny(List<? extends Action> actions, List<Action> own) {
        return actions.stream().anyMatch(a -> own.stream().anyMatch(o -> o == a));
    }

    /** Refuses a copy of a build that already has a copy, waiting in the queue or started since. */
    @Extension
    @Restricted(NoExternalUse.class)
    public static final class Refuse extends Queue.QueueDecisionHandler {

        @Override
        public boolean shouldSchedule(Queue.Task p, List<Action> actions) {
            if (!(p instanceof WorkflowJob job)
                    || job.getProperty(BuildRetryJobProperty.class) == null
                    || !BuildRetryGlobalConfiguration.get().isEnabled()) {
                return true;
            }
            // The plugin's own retries build new objects, so only another plugin's copies share them.
            List<Action> own = ownObjects(actions);
            if (own.isEmpty()) {
                return true;
            }
            for (Queue.Item item : Jenkins.get().getQueue().getItems(job)) {
                if (sharesAny(item.getAllActions(), own)) {
                    RefusedAction refused = item.getAction(RefusedAction.class);
                    if (refused == null) {
                        refused = new RefusedAction();
                        item.addAction(refused);
                    }
                    refused.add();
                    LOGGER.info(() -> job.getFullName() + ": refused a second copy of queue item " + item.getId());
                    return false;
                }
            }
            WorkflowRun source = sourceOf(job, actions);
            if (source == null) {
                return true;
            }
            WorkflowRun b = source.getNextBuild();
            for (int i = 0; b != null && i < BUILDS_CHECKED; i++, b = b.getNextBuild()) {
                CopyOfAction marker = b.getAction(CopyOfAction.class);
                if (marker != null && marker.getSource() == source.getNumber()) {
                    refusedLater(job, source, b);
                    return false;
                }
            }
            return true;
        }

        private static void refusedLater(WorkflowJob job, WorkflowRun source, WorkflowRun copy) {
            LOGGER.info(() -> job.getFullName() + ": refused another copy of #" + source.getNumber() + "; #"
                    + copy.getNumber() + " already copies it");
            if (!copy.isBuilding()) {
                return;
            }
            try {
                copy.asFlowExecutionOwner().getListener().getLogger().println(REFUSED_LATER_LINE);
            } catch (IOException e) {
                LOGGER.log(Level.FINE, "Could not write to the log of " + copy, e);
            }
        }
    }

    /** Says so in the log of the copy that runs. */
    @Extension
    @Restricted(NoExternalUse.class)
    public static final class Started extends RunListener<WorkflowRun> {

        @Override
        public void onStarted(WorkflowRun run, @NonNull TaskListener listener) {
            RefusedAction refused = run.getAction(RefusedAction.class);
            if (refused != null) {
                listener.getLogger().println(REFUSED_LINE + refused.getCount());
            }
        }
    }
}
