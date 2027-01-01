/*
 * Copyright 2026-2027 XiaoTong6666
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * SPDX-License-Identifier: Apache-2.0
 */

package io.github.xiaotong6666.meowscope.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.captionBar
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.xiaotong6666.meowscope.R
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassNavigationBar
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.glass.GlassNavigationRail
import top.yukonga.miuix.kmp.glass.GlassNavigationRailDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationRailState
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.glass.rememberGlassNavigationRailState
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.AppSettings
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.icon.symbol.HomeScreen
import top.yukonga.miuix.kmp.icon.symbol.Play
import top.yukonga.miuix.kmp.symbol.Symbol
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerInterceptionMode
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import top.yukonga.miuix.kmp.utils.springAnimateToPage

internal enum class Tab(@StringRes val label: Int, val symbol: VariableSymbol) {
    Home(R.string.tab_home, MiuixIcons.Symbol.HomeScreen),
    Projects(R.string.tab_configuration, MiuixIcons.Symbol.Folder),
    Run(R.string.tab_run, MiuixIcons.Symbol.Play),
    Settings(R.string.tab_settings, MiuixIcons.Symbol.AppSettings),
}

// The floating rail occupies space in addition to the safe area. Read progress only at layout time.
private class RailInsets(private val rail: GlassNavigationRailState) : WindowInsets {
    private fun width(density: Density) = with(density) {
        ((GlassNavigationRailDefaults.Margin + GlassNavigationRailDefaults.ExpandedWidth) * rail.progress).roundToPx()
    }

    override fun getLeft(density: Density, layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Ltr) width(density) else 0
    override fun getRight(density: Density, layoutDirection: LayoutDirection) = if (layoutDirection == LayoutDirection.Rtl) width(density) else 0
    override fun getTop(density: Density) = 0
    override fun getBottom(density: Density) = 0
}

@Composable
internal fun BarButton(
    icon: VariableSymbol,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    GlassIconButton(onClick = onClick, modifier = modifier) {
        Symbol(
            symbol = icon,
            contentDescription = label,
            tint = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.size(28.dp).graphicsLayer {
                scaleX = if (icon == MiuixIcons.Symbol.ChevronBackward && rtl) -1f else 1f
            },
        )
    }
}

private fun Modifier.pageAccess(active: Boolean): Modifier = if (active) this else focusProperties { onEnter = { cancelFocusChange() } }.clearAndSetSemantics { }

@Composable
private fun safeInsets() = WindowInsets.systemBars.union(WindowInsets.captionBar).union(WindowInsets.displayCutout)

@Composable
private fun androidx.compose.foundation.layout.BoxWithConstraintsScope.isWide(safe: WindowInsets): Boolean {
    val padding = safe.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val width = maxWidth - padding.calculateLeftPadding(direction) - padding.calculateRightPadding(direction)
    return width >= 600.dp && (maxWidth >= 840.dp || maxHeight < maxWidth * 1.2f)
}

// The pager and glass navigation share one state across portrait, landscape and resizing.
@Composable
internal fun MainPager(
    active: Boolean,
    popupOpen: Boolean,
    actions: @Composable RowScope.(Tab) -> Unit,
    content: @Composable ColumnScope.(Tab, (Tab) -> Unit) -> Unit,
) {
    val pager = rememberPagerState { Tab.entries.size }
    val scope = rememberCoroutineScope()
    val fling = PagerDefaults.flingBehavior(state = pager, snapAnimationSpec = PagerNavigationSpringSpec)
    val enabled = active && !popupOpen
    var requested by remember { mutableStateOf<Int?>(null) }
    val selected = requested ?: if (pager.isScrollInProgress) pager.currentPage else pager.settledPage
    val select: (Int) -> Unit = { index ->
        if (enabled && index != selected) {
            requested = index
            scope.launch {
                try {
                    pager.springAnimateToPage(index)
                } finally {
                    if (requested == index) requested = null
                }
            }
        }
    }
    LaunchedEffect(enabled) {
        if (!enabled && (pager.isScrollInProgress || pager.currentPageOffsetFraction != 0f)) {
            requested = null
            pager.requestScrollToPage(pager.currentPage)
        }
    }
    val safe = safeInsets()
    val labels = Tab.entries.map { stringResource(it.label) }
    val items = remember(labels) {
        Tab.entries.map { GlassNavigationItem(icon = it.symbol.toImageVector(), label = labels[it.ordinal]) }
    }
    val surface = MiuixTheme.colorScheme.surface
    val navigationBackdrop = if (LocalPageBackdrop.current != null) rememberLayerBackdrop(backgroundColor = surface) else null
    BoxWithConstraints(Modifier.fillMaxSize().pageAccess(active)) {
        val wide = isWide(safe)
        val expanded = maxWidth >= 1200.dp
        val rail = rememberGlassNavigationRailState(initialExpanded = expanded)
        var lastWidthRange by rememberSaveable { mutableStateOf(expanded) }
        LaunchedEffect(expanded) {
            if (expanded != lastWidthRange) {
                rail.expanded = expanded
                lastWidthRange = expanded
            }
        }
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0),
            popupHost = {},
            bottomBar = {
                if (!wide) {
                    GlassNavigationBar(
                        items = items,
                        selectedIndex = selected,
                        onSelect = select,
                        backdrop = navigationBackdrop,
                        capsuleMaxWidth = GlassNavigationBarDefaults.maxWidth(items.size),
                        modifier = Modifier.padding(horizontal = 24.dp),
                    )
                }
            },
        ) { bottom ->
            HorizontalPager(
                state = pager,
                modifier = Modifier.fillMaxSize().record(navigationBackdrop).pagerGestureOverride(
                    pagerState = pager,
                    flingBehavior = fling,
                    mode = PagerInterceptionMode.CrossAxis,
                    enabled = enabled,
                    onTriggered = { requested = null },
                ),
                flingBehavior = fling,
                userScrollEnabled = false,
                pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                beyondViewportPageCount = 1,
                key = { Tab.entries[it].name },
            ) { index ->
                val tab = Tab.entries[index]
                ScopePage(
                    title = if (tab == Tab.Home) stringResource(R.string.app_name) else labels[index],
                    active = active && index == pager.settledPage,
                    outerPadding = bottom,
                    rail = if (wide) rail else null,
                    actions = { actions(tab) },
                ) { content(tab) { select(it.ordinal) } }
            }
        }
        if (wide) {
            GlassNavigationRail(
                items = items,
                selectedIndex = selected,
                onSelect = select,
                state = rail,
                backdrop = navigationBackdrop,
                modifier = Modifier.windowInsetsPadding(
                    safe.union(WindowInsets(top = GlassNavigationRailDefaults.MinTopInset))
                        .exclude(WindowInsets(bottom = GlassNavigationRailDefaults.Margin)),
                ),
                defaultWindowInsetsPadding = false,
                expandContentDescription = stringResource(R.string.nav_expand),
                collapseContentDescription = stringResource(R.string.nav_collapse),
            )
        }
    }
}

// Both Scaffolds measure from the window edges. The bottom capsule already includes the system inset.
private class PagePadding(private val inner: PaddingValues, private val outer: PaddingValues) : PaddingValues by inner {
    override fun calculateBottomPadding() = maxOf(inner.calculateBottomPadding(), outer.calculateBottomPadding())
}

@Composable
internal fun ScopePage(
    title: String,
    onBack: (() -> Unit)? = null,
    active: Boolean = true,
    outerPadding: PaddingValues? = null,
    rail: GlassNavigationRailState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val safe = safeInsets()
    val surface = MiuixTheme.colorScheme.surface
    val bars = if (LocalPageBackdrop.current != null) rememberLayerBackdrop(backgroundColor = surface) else null
    val body = rememberScrollState()
    val behavior = MiuixScrollBehavior()
    val bounce: (Float) -> Unit = remember(behavior) { { behavior.state.overscrollOffset = it } }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().pageAccess(active)) {
        val wide = isWide(safe)
        val aligned = safe.union(WindowInsets(top = GlassNavigationRailDefaults.MinTopInset))
        val inset = Modifier.windowInsetsPadding(safe.only(WindowInsetsSides.Horizontal))
        val pane = if (rail != null) inset.padding(remember(rail) { RailInsets(rail) }.asPaddingValues()) else inset
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = safe.only(WindowInsetsSides.Vertical),
            popupHost = {},
            topBar = {
                GlassTopAppBar(
                    title = title,
                    isContentScrolled = body.canScrollBackward,
                    expandable = !wide,
                    scrollBehavior = behavior,
                    backdrop = bars,
                    progressiveBlur = bars != null,
                    defaultWindowInsetsPadding = false,
                    contentModifier = pane.windowInsetsPadding(aligned.only(WindowInsetsSides.Top))
                        .consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Top)),
                    titleAlpha = { rail?.progress ?: 1f },
                    centerObstructionStart = if (rail != null && !rail.expanded && rail.collapsedWidth > 0.dp) rail.collapsedStart else Dp.Unspecified,
                    navigationIcon = {
                        if (onBack != null) {
                            BarButton(MiuixIcons.Symbol.ChevronBackward, stringResource(R.string.back), Modifier.focusRequester(LocalDialogFocus.current.fallback), onBack)
                        }
                    },
                    actions = { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions) },
                )
            },
        ) { inner ->
            val padding = if (outerPadding == null) inner else remember(inner, outerPadding) { PagePadding(inner, outerPadding) }
            val background = if (bars == null) Modifier.background(surface) else Modifier.record(bars)
            Box(Modifier.fillMaxSize().then(background).then(pane), contentAlignment = Alignment.TopCenter) {
                Column(
                    modifier = Modifier.widthIn(max = 840.dp).fillMaxSize()
                        .overScrollVertical(onOffsetChanged = bounce)
                        .nestedScroll(behavior.nestedScrollConnection)
                        .consumeWindowInsets(padding)
                        .imePadding()
                        .verticalScroll(body, overscrollEffect = null)
                        .padding(padding)
                        .padding(horizontal = 12.dp)
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    content = content,
                )
            }
        }
    }
}
