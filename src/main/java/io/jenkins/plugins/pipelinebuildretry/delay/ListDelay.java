package io.jenkins.plugins.pipelinebuildretry.delay;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.Extension;
import hudson.model.Item;
import hudson.util.FormValidation;
import io.jenkins.plugins.pipelinebuildretry.FormText;
import io.jenkins.plugins.pipelinebuildretry.core.DelaySpec;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.AncestorInPath;
import org.kohsuke.stapler.DataBoundConstructor;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/** A delay per retry, in seconds: the first value before retry 1, and so on; the last value repeats. */
public class ListDelay extends RetryDelay {

    private final List<Integer> seconds;

    @DataBoundConstructor
    public ListDelay(Object seconds) {
        List<Integer> values = DelayForms.seconds(seconds);
        if (values.isEmpty()) {
            throw new IllegalArgumentException("listDelay: seconds must be a non-empty list");
        }
        for (Integer s : values) {
            if (s == null || s < 0) {
                throw new IllegalArgumentException("listDelay: every value in seconds must be at least 0");
            }
        }
        this.seconds = values;
    }

    public List<Integer> getSeconds() {
        return Collections.unmodifiableList(seconds);
    }

    /** The values as the job page shows them: "30, 90, 180". */
    public String getSecondsText() {
        return seconds.stream().map(String::valueOf).collect(Collectors.joining(", "));
    }

    @Override
    public DelaySpec toSpec() {
        return DelaySpec.list(seconds);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof ListDelay that && that.seconds.equals(seconds);
    }

    @Override
    public int hashCode() {
        return seconds.hashCode();
    }

    /** Descriptor for {@link ListDelay}. */
    @Extension
    @Symbol("listDelay")
    public static class DescriptorImpl extends RetryDelayDescriptor {
        @NonNull
        @Override
        public String getDisplayName() {
            return "List";
        }

        @POST
        public FormValidation doCheckSeconds(@AncestorInPath Item item, @QueryParameter String value) {
            if (!FormText.canConfigure(item)) {
                return FormValidation.ok();
            }
            try {
                DelayForms.parseSeconds(value);
                return FormValidation.ok();
            } catch (IllegalArgumentException e) {
                return FormValidation.error(e.getMessage());
            }
        }
    }
}
