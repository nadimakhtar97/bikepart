package com.nadim.bikepart.ui.theme

import androidx.compose.ui.graphics.Color
import com.microsoft.fluentui.theme.token.FluentAliasTokens
import com.microsoft.fluentui.theme.token.FluentColor
import com.microsoft.fluentui.theme.token.IAliasTokens
import com.microsoft.fluentui.theme.token.TokenSet

/** Keep complete demo definitions intact and adapt colors through the shared Fluent scope. */
internal fun shopAccessibleAliasTokens(native: IAliasTokens): IAliasTokens {
    val accessible = if (native is M365AliasTokens) AccessibleM365AliasTokens(native) else native
    return BlackCanvasAliasTokens(accessible)
}

/** Match the reference's true-black dark canvas while retaining Fluent surface and brand roles. */
private class BlackCanvasAliasTokens(private val native: IAliasTokens) : IAliasTokens by native {
    override val neutralBackgroundColor =
        TokenSet<FluentAliasTokens.NeutralBackgroundColorTokens, FluentColor> { role ->
            val source = native.neutralBackgroundColor[role]
            if (role == FluentAliasTokens.NeutralBackgroundColorTokens.CanvasBackground)
                source.copy(dark = Color.Black)
            else source
        }
}

private class AccessibleM365AliasTokens(private val native: IAliasTokens) : IAliasTokens by native {
    override val brandForegroundColor = TokenSet<FluentAliasTokens.BrandForegroundColorTokens, FluentColor> { role ->
        val source = native.brandForegroundColor[role]
        // Native M365 Color100 is 3.62:1 on Background3 / 4.10:1 on Background2.
        // Its existing Color110 is the next ramp step: one role feeds native controls and the bridge.
        if (role == FluentAliasTokens.BrandForegroundColorTokens.BrandForeground1)
            source.copy(dark = native.brandColor[FluentAliasTokens.BrandColorTokens.Color110]) else source
    }
}
