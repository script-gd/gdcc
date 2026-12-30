package gd.script.gdcc.frontend.lowering.cfg.item;

import dev.superice.gdparser.frontend.ast.Node;
import gd.script.gdcc.frontend.lowering.cfg.FrontendCfgGraph;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/// A subscript always indexes an already evaluated container. In `obj.p[key]` a separate
/// member read captures `p` once, so evaluating the key cannot cause a second getter call.
///
/// @param subscriptAnchor source of the indexing operation
/// @param baseValueId frozen container, not the owner of the member
/// @param argumentValueIds index operands in source order
/// @param resultValueId value published by the read
public record SubscriptLoadItem(
        @NotNull Node subscriptAnchor,
        @NotNull String baseValueId,
        @NotNull List<String> argumentValueIds,
        @NotNull String resultValueId
) implements ValueOpItem {
    public SubscriptLoadItem {
        Objects.requireNonNull(subscriptAnchor, "subscriptAnchor must not be null");
        baseValueId = FrontendCfgGraph.validateValueId(baseValueId, "baseValueId");
        argumentValueIds = FrontendCfgItemSupport.copyValueIds(argumentValueIds, "argumentValueIds");
        resultValueId = FrontendCfgGraph.validateValueId(resultValueId, "resultValueId");
    }

    @Override
    public @NotNull Node anchor() {
        return subscriptAnchor;
    }

    @Override
    public @NotNull String resultValueIdOrNull() {
        return resultValueId;
    }

    @Override
    public @NotNull List<String> operandValueIds() {
        var operands = new ArrayList<String>(1 + argumentValueIds.size());
        operands.add(baseValueId);
        operands.addAll(argumentValueIds);
        return List.copyOf(operands);
    }
}
