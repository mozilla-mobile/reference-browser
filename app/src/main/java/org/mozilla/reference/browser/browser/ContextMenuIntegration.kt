/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.reference.browser.browser

import android.content.Context
import android.os.Environment
import android.view.View
import androidx.fragment.app.FragmentManager
import mozilla.components.browser.state.store.BrowserStore
import mozilla.components.concept.engine.EngineView
import mozilla.components.feature.contextmenu.ContextMenuCandidate
import mozilla.components.feature.contextmenu.ContextMenuCandidate.Companion.createCopyImageLocationCandidate
import mozilla.components.feature.contextmenu.ContextMenuCandidate.Companion.createCopyLinkCandidate
import mozilla.components.feature.contextmenu.ContextMenuCandidate.Companion.createOpenImageInNewTabCandidate
import mozilla.components.feature.contextmenu.ContextMenuCandidate.Companion.createSaveImageCandidate
import mozilla.components.feature.contextmenu.ContextMenuCandidate.Companion.createShareLinkCandidate
import mozilla.components.feature.contextmenu.ContextMenuFeature
import mozilla.components.feature.contextmenu.ContextMenuUseCases
import mozilla.components.feature.enterprise.sso.PrivateBrowsingModeAvailability
import mozilla.components.feature.tabs.TabsUseCases
import mozilla.components.support.base.feature.LifecycleAwareFeature
import mozilla.components.ui.widgets.DefaultSnackbarDelegate
import org.mozilla.reference.browser.ext.components

/**
 * Long-press context menu for page content. Custom tabs and PWAs (a non-null [sessionId]) get a shorter menu: copy and
 * share link, open image in a new tab, save image and copy image location.
 */
@Suppress("LongParameterList")
class ContextMenuIntegration(
    context: Context,
    fragmentManager: FragmentManager,
    browserStore: BrowserStore,
    tabsUseCases: TabsUseCases,
    contextMenuUseCases: ContextMenuUseCases,
    engineView: EngineView,
    parentView: View,
    sessionId: String? = null,
) : LifecycleAwareFeature {
    private val candidates = run {
        if (sessionId != null) {
            val snackbarDelegate = DefaultSnackbarDelegate()
            listOf(
                createCopyLinkCandidate(context, parentView, snackbarDelegate),
                createShareLinkCandidate(context),
                createOpenImageInNewTabCandidate(context, tabsUseCases, parentView, snackbarDelegate),
                createSaveImageCandidate(
                    context,
                    contextMenuUseCases,
                    downloadsLocation = {
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
                    },
                ),
                createCopyImageLocationCandidate(context, parentView, snackbarDelegate),
            )
        } else {
            ContextMenuCandidate.defaultCandidates(
                    context,
                    tabsUseCases,
                    contextMenuUseCases,
                    parentView,
                    downloadsLocation = {
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path
                    },
                )
                .map { candidate ->
                    if (candidate.id == OPEN_IN_PRIVATE_TAB_ID) candidate.hiddenWhenPrivateBrowsingIsDisabled(context)
                    else candidate
                }
        }
    }

    private val feature =
        ContextMenuFeature(
            fragmentManager,
            browserStore,
            candidates,
            engineView,
            contextMenuUseCases,
        )

    override fun start() {
        feature.start()
    }

    override fun stop() {
        feature.stop()
    }
}

/** The id of the "Open link in private tab" candidate of android-components. */
private const val OPEN_IN_PRIVATE_TAB_ID = "mozac.feature.contextmenu.open_in_private_tab"

/**
 * Hides this candidate when the enterprise `PrivateBrowsingModeAvailability` policy disables private browsing. The
 * store does not add the private tab in that case, thus the menu must not show a "tab opened" message.
 */
private fun ContextMenuCandidate.hiddenWhenPrivateBrowsingIsDisabled(context: Context) =
    copy(
        showFor = { tab, hitResult ->
            context.components.enterpriseSso.privateBrowsingModeAvailability !=
                PrivateBrowsingModeAvailability.Disabled && showFor(tab, hitResult)
        },
    )
