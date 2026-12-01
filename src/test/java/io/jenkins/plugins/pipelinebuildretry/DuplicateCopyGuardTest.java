package io.jenkins.plugins.pipelinebuildretry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.Action;
import hudson.model.Cause;
import hudson.model.CauseAction;
import hudson.model.InvisibleAction;
import hudson.model.Queue;
import hudson.model.queue.ScheduleResult;
import java.util.List;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class DuplicateCopyGuardTest {

    private static final String REFUSED =
            "[Build Retry] another plugin queued this build more than once; duplicate copies refused: ";
    private static final String REFUSED_LATER =
            "[Build Retry] another plugin queued the build this one copies again; that duplicate copy was refused";

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        j = rule;
    }

    private WorkflowRun firstBuild(boolean withBuildRetry) throws Exception {
        WorkflowJob p = j.createProject(WorkflowJob.class);
        String props = withBuildRetry ? "properties([buildRetry(maxSchedule: 1, delay: fixedDelay(600))])\n" : "";
        p.setDefinition(new CpsFlowDefinition(props + "echo 'hi'\nif (currentBuild.number > 1) { sleep 6 }", true));
        WorkflowRun r = j.assertBuildStatusSuccess(p.scheduleBuild2(0, new CauseAction(new Cause.UserIdCause())));
        r.addAction(new KeepsItsOwnQueueItem());
        return r;
    }

    /** Queues a copy the way a cloud plugin does for each executor it loses: every action of the run. */
    private ScheduleResult copyOf(WorkflowRun r) {
        List<Action> actions = r.getActions().stream()
                .filter(a -> !a.getClass().getName().endsWith(".ExecutionModelAction"))
                .toList();
        return j.jenkins.getQueue().schedule2(r.getParent(), 5, actions);
    }

    private WorkflowRun started(WorkflowJob p, int number) throws Exception {
        for (int i = 0; i < 300; i++) {
            WorkflowRun r = p.getBuildByNumber(number);
            if (r != null && r.isBuilding()) {
                return r;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("build #" + number + " did not start");
    }

    @Test
    void aSecondCopyOfOneBuildIsRefused() throws Exception {
        WorkflowRun first = firstBuild(true);
        assertTrue(copyOf(first).isAccepted());
        assertTrue(copyOf(first).isRefused(), "the second copy is refused");
        j.waitUntilNoActivity();
        assertEquals(2, first.getParent().getBuilds().size(), "one copy ran");
        WorkflowRun copy = first.getParent().getBuildByNumber(2);
        j.assertBuildStatusSuccess(copy);
        j.assertLogContains(REFUSED + "1", copy);
    }

    @Test
    void aCopyOfThatCopyDoesNotRepeatTheLine() throws Exception {
        WorkflowRun first = firstBuild(true);
        copyOf(first);
        copyOf(first);
        j.waitUntilNoActivity();
        WorkflowRun copy = first.getParent().getBuildByNumber(2);
        assertTrue(copyOf(copy).isAccepted());
        j.waitUntilNoActivity();
        WorkflowRun copyOfCopy = first.getParent().getBuildByNumber(3);
        j.assertBuildStatusSuccess(copyOfCopy);
        j.assertLogNotContains(REFUSED, copyOfCopy);
    }

    @Test
    void aJobWithoutBuildRetryRunsBothCopies() throws Exception {
        WorkflowRun first = firstBuild(false);
        assertTrue(copyOf(first).isAccepted());
        assertTrue(copyOf(first).isAccepted());
        j.waitUntilNoActivity();
        assertEquals(3, first.getParent().getBuilds().size());
    }

    @Test
    void theOffSwitchRunsBothCopies() throws Exception {
        WorkflowRun first = firstBuild(true);
        BuildRetryGlobalConfiguration.get().setEnabled(false);
        assertTrue(copyOf(first).isAccepted());
        assertTrue(copyOf(first).isAccepted());
        j.waitUntilNoActivity();
        assertEquals(3, first.getParent().getBuilds().size());
    }

    @Test
    void aNewBuildQueuedWhileACopyWaitsIsKept() throws Exception {
        WorkflowRun first = firstBuild(true);
        assertTrue(copyOf(first).isAccepted());
        ScheduleResult fresh =
                j.jenkins.getQueue().schedule2(first.getParent(), 5, List.of(new CauseAction(new Cause.UserIdCause())));
        assertTrue(fresh.isAccepted());
        j.waitUntilNoActivity();
        assertEquals(3, first.getParent().getBuilds().size());
        for (WorkflowRun r : first.getParent().getBuilds()) {
            j.assertLogNotContains(REFUSED, r);
        }
    }

    @Test
    void aCopyQueuedAfterTheFirstCopyStartedIsRefused() throws Exception {
        WorkflowRun first = firstBuild(true);
        assertTrue(copyOf(first).isAccepted());
        WorkflowRun copy = started(first.getParent(), 2);
        assertTrue(copyOf(first).isRefused(), "a copy of the same build is refused while the first copy runs");
        j.waitUntilNoActivity();
        assertEquals(2, first.getParent().getBuilds().size(), "only the first copy ran");
        j.assertLogContains(REFUSED_LATER, copy);
    }

    @Test
    void aCopyOfTheRunningCopyIsKept() throws Exception {
        WorkflowRun first = firstBuild(true);
        assertTrue(copyOf(first).isAccepted());
        WorkflowRun copy = started(first.getParent(), 2);
        assertTrue(copyOf(copy).isAccepted(), "the running copy may lose its own agent");
        j.waitUntilNoActivity();
        assertEquals(3, first.getParent().getBuilds().size());
    }

    @Test
    void aNewBuildWhileTheCopyRunsIsKept() throws Exception {
        WorkflowRun first = firstBuild(true);
        assertTrue(copyOf(first).isAccepted());
        started(first.getParent(), 2);
        ScheduleResult fresh =
                j.jenkins.getQueue().schedule2(first.getParent(), 0, List.of(new CauseAction(new Cause.UserIdCause())));
        assertTrue(fresh.isAccepted());
        j.waitUntilNoActivity();
        assertEquals(3, first.getParent().getBuilds().size());
    }

    @Test
    void aSecondCopyOfTheRunningCopyIsRefused() throws Exception {
        WorkflowRun first = firstBuild(true);
        assertTrue(copyOf(first).isAccepted());
        WorkflowRun copy = started(first.getParent(), 2);
        assertTrue(copyOf(copy).isAccepted());
        started(first.getParent(), 3);
        assertTrue(copyOf(copy).isRefused(), "#3 already copies #2");
        j.waitUntilNoActivity();
        assertEquals(3, first.getParent().getBuilds().size());
    }

    @Test
    void aCopyOfAnotherBuildIsKept() throws Exception {
        WorkflowRun first = firstBuild(true);
        WorkflowRun second = j.assertBuildStatusSuccess(
                first.getParent().scheduleBuild2(0, new CauseAction(new Cause.UserIdCause())));
        second.addAction(new KeepsItsOwnQueueItem());
        assertTrue(copyOf(first).isAccepted());
        started(first.getParent(), 3);
        assertTrue(copyOf(second).isAccepted(), "#3 copies #1, not #2");
        j.waitUntilNoActivity();
        assertEquals(4, first.getParent().getBuilds().size());
    }

    /** Stands in for a copied action that stops Jenkins from merging the copies into one queue item. */
    public static final class KeepsItsOwnQueueItem extends InvisibleAction implements Queue.QueueAction {
        @Override
        public boolean shouldSchedule(List<Action> actions) {
            return true;
        }
    }
}
