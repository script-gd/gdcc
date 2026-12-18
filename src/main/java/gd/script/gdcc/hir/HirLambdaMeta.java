package gd.script.gdcc.hir;

import gd.script.gdcc.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/// Source identity retained across edits and serialization, not derived from a construction site.
///
/// @param sourceIdentityKey the original lambda identity used for hot reload
/// @param callSiteContext   the original context descriptor, if recorded
public record HirLambdaMeta(@NotNull String sourceIdentityKey, @Nullable String callSiteContext) {
    public HirLambdaMeta {
        sourceIdentityKey = StringUtil.requireUnicodeNonBlank(sourceIdentityKey, "sourceIdentityKey");
        if (callSiteContext != null) {
            callSiteContext = StringUtil.requireUnicodeNonBlank(callSiteContext, "callSiteContext");
        }
    }
}
