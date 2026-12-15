/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.reference.browser.tabs

import android.content.Context
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.BlendModeColorFilterCompat.createBlendModeColorFilterCompat
import androidx.core.graphics.BlendModeCompat.SRC_IN
import com.google.android.material.tabs.TabLayout
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.feature.tabs.tabstray.TabsFeature
import mozilla.components.ui.colors.R as colorsR
import mozilla.components.ui.icons.R as iconsR

/** Tab strip at the top of the tabs tray that switches it between normal and private tabs. */
class TabsPanel
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : TabLayout(context, attrs), TabLayout.OnTabSelectedListener {
    private var normalTab: Tab = newNormalTab()
    private var privateTab: Tab = newPrivateTab()
    private var availability = PrivateBrowsingModeAvailability.Available
    private var tabsFeature: TabsFeature? = null
    private var updateTabsToolbar: ((isPrivate: Boolean) -> Unit)? = null

    init {
        addOnTabSelectedListener(this)

        addTab(normalTab)
        addTab(privateTab)
    }

    /**
     * Supplies the collaborators after inflation, since this view is created from XML and the [TabsFeature] only exists
     * once the tabs tray fragment has built it.
     */
    fun initialize(
        tabsFeature: TabsFeature?,
        updateTabsToolbar: (isPrivate: Boolean) -> Unit,
    ) {
        this.tabsFeature = tabsFeature
        this.updateTabsToolbar = updateTabsToolbar
    }

    /**
     * Shows only the pages that the `PrivateBrowsingModeAvailability` policy permits, and selects a permitted page.
     * When both pages are permitted again, the selected page stays selected.
     */
    fun setPrivateBrowsingModeAvailability(availability: PrivateBrowsingModeAvailability) {
        if (availability == this.availability) return
        this.availability = availability
        val privateSelected = privateTab.isSelected

        // TabLayout resets a removed tab (also its icon), thus make new tabs.
        removeAllTabs()
        normalTab = newNormalTab()
        privateTab = newPrivateTab()
        if (availability != PrivateBrowsingModeAvailability.Forced) addTab(normalTab, false)
        if (availability != PrivateBrowsingModeAvailability.Disabled) addTab(privateTab, false)

        when (availability) {
            PrivateBrowsingModeAvailability.Available -> if (privateSelected) privateTab else normalTab
            PrivateBrowsingModeAvailability.Disabled -> normalTab
            PrivateBrowsingModeAvailability.Forced -> privateTab
        }.select()
    }

    private fun newNormalTab(): Tab =
        newTab().apply {
            contentDescription = "Tabs"
            icon = resources.getThemedDrawable(iconsR.drawable.mozac_ic_tab_24)
        }

    private fun newPrivateTab(): Tab =
        newTab().apply {
            contentDescription = "Private tabs"
            icon = resources.getThemedDrawable(iconsR.drawable.mozac_ic_private_mode_24)
        }

    override fun onTabSelected(tab: Tab?) {
        // Tint the selected tab's icon.
        tab?.icon?.colorTint(colorsR.color.photonPurple50)

        tabsFeature?.filterTabs { tabSessionState ->
            if (tab == normalTab) {
                !tabSessionState.content.private
            } else {
                tabSessionState.content.private
            }
        }

        updateTabsToolbar?.invoke(tab == privateTab)
    }

    override fun onTabReselected(tab: Tab?) {
        // no-op
    }

    override fun onTabUnselected(tab: Tab?) {
        // Clear the tint for the unselected tab's icon.
        tab?.icon?.colorFilter = null
    }

    private fun Resources.getThemedDrawable(@DrawableRes resId: Int) =
        ResourcesCompat.getDrawable(resources, resId, context.theme)

    private fun Drawable.colorTint(@ColorRes color: Int) = apply {
        mutate()
        colorFilter = createBlendModeColorFilterCompat(ContextCompat.getColor(context, color), SRC_IN)
    }
}
