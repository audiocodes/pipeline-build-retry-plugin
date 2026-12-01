package io.jenkins.plugins.pipelinebuildretry;

import static org.junit.jupiter.api.Assertions.assertNull;

import hudson.FilePath;
import hudson.model.Action;
import hudson.model.Result;
import hudson.model.Run;
import hudson.model.TaskListener;
import java.util.List;
import org.jenkinsci.plugins.workflow.cps.CpsFlowDefinition;
import org.jenkinsci.plugins.workflow.job.WorkflowJob;
import org.jenkinsci.plugins.workflow.job.WorkflowRun;
import org.jenkinsci.plugins.workflow.libs.GlobalLibraries;
import org.jenkinsci.plugins.workflow.libs.LibraryConfiguration;
import org.jenkinsci.plugins.workflow.libs.LibraryRetriever;
import org.jenkinsci.plugins.workflow.libs.LibraryRetrieverDescriptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.TestExtension;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class CopiedLibrariesGuardTest {

    private static final String REMOVED =
            "[Build Retry] removed the library record copied from an earlier build, so the libraries load again";

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        j = rule;
        LibraryConfiguration lib = new LibraryConfiguration("lib", new InlineRetriever());
        lib.setDefaultVersion("main");
        GlobalLibraries.get().setLibraries(List.of(lib));
    }

    private WorkflowJob job(boolean withBuildRetry) throws Exception {
        WorkflowJob p = j.createProject(WorkflowJob.class);
        String props = withBuildRetry ? "properties([buildRetry(maxSchedule: 1, delay: fixedDelay(600))])\n" : "";
        p.setDefinition(new CpsFlowDefinition("@Library('lib') _\n" + props + "hello()", true));
        return p;
    }

    /** Queues a copy the way a cloud plugin does after losing the agent: every action of the run. */
    private WorkflowRun copyOf(WorkflowRun r) throws Exception {
        List<Action> actions = r.getActions().stream()
                .filter(a -> !a.getClass().getName().endsWith(".ExecutionModelAction"))
                .toList();
        j.jenkins.getQueue().schedule2(r.getParent(), 0, actions);
        j.waitUntilNoActivity();
        return r.getParent().getBuildByNumber(r.getNumber() + 1);
    }

    @Test
    void aCopyOfABuildThatLoadedLibrariesLoadsThemAgain() throws Exception {
        WorkflowRun first = j.buildAndAssertSuccess(job(true));
        j.assertLogNotContains(REMOVED, first);
        WorkflowRun copy = copyOf(first);
        j.assertBuildStatus(Result.SUCCESS, copy);
        j.assertLogContains("hello from lib", copy);
        j.assertLogContains(REMOVED, copy);
    }

    @Test
    void aJobWithoutBuildRetryIsLeftAlone() throws Exception {
        WorkflowRun copy = copyOf(j.buildAndAssertSuccess(job(false)));
        j.assertBuildStatus(Result.FAILURE, copy);
        j.assertLogNotContains(REMOVED, copy);
    }

    @Test
    void theOffSwitchLeavesTheCopyAlone() throws Exception {
        WorkflowRun first = j.buildAndAssertSuccess(job(true));
        BuildRetryGlobalConfiguration.get().setEnabled(false);
        WorkflowRun copy = copyOf(first);
        j.assertBuildStatus(Result.FAILURE, copy);
        j.assertLogNotContains(REMOVED, copy);
    }

    @Test
    void aCopyOfThatCopyWithTheSwitchOffDoesNotRepeatTheLine() throws Exception {
        WorkflowRun copy = copyOf(j.buildAndAssertSuccess(job(true)));
        j.assertLogContains(REMOVED, copy);
        BuildRetryGlobalConfiguration.get().setEnabled(false);
        WorkflowRun copyOfCopy = copyOf(copy);
        j.assertLogNotContains(REMOVED, copyOfCopy);
    }

    @Test
    void aBuildQueuedWithoutTheRecordKeepsNone() throws Exception {
        WorkflowJob p = job(true);
        j.buildAndAssertSuccess(p);
        WorkflowRun second = j.buildAndAssertSuccess(p);
        j.assertLogNotContains(REMOVED, second);
        assertNull(second.getAction(CopiedLibrariesGuard.RemovedAction.class), "no marker on a normal build");
    }

    /** Writes a one-step library, so the test needs no SCM. */
    public static final class InlineRetriever extends LibraryRetriever {

        @Override
        public void retrieve(
                String name, String version, boolean changelog, FilePath target, Run<?, ?> run, TaskListener listener)
                throws Exception {
            retrieve(name, version, target, run, listener);
        }

        @Override
        public void retrieve(String name, String version, FilePath target, Run<?, ?> run, TaskListener listener)
                throws Exception {
            target.child("vars/hello.groovy").write("def call() { echo 'hello from lib' }\n", "UTF-8");
        }

        @TestExtension
        public static final class DescriptorImpl extends LibraryRetrieverDescriptor {}
    }
}
