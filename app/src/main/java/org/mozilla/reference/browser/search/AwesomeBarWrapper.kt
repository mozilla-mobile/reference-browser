/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/. */

package org.mozilla.reference.browser.search

import android.content.Context
import android.util.AttributeSet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.AbstractComposeView
import mozilla.components.compose.browser.awesomebar.AwesomeBar
import mozilla.components.compose.browser.awesomebar.AwesomeBarDefaults
import mozilla.components.compose.browser.awesomebar.AwesomeBarOrientation
import mozilla.components.concept.awesomebar.AwesomeBar
import mozilla.components.concept.awesomebar.AwesomeBar.GroupedSuggestion
import mozilla.components.support.ktx.android.view.hideKeyboard
import org.mozilla.reference.browser.ext.components

private val backgroundColor = Color(0xff222222)
private val titleColor = Color(0xffffffff)
private val descriptionColor = Color(0xffdddddd)

/**
 * This wrapper wraps the `AwesomeBar()` composable and exposes it as a `View` and `concept-awesomebar` implementation
 * to be integrated as a `View` until more parts of the app have been refactored to use Jetpack Compose.
 */
class AwesomeBarWrapper
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : AbstractComposeView(context, attrs, defStyleAttr), AwesomeBar {
    private val providers = mutableStateOf(emptyList<AwesomeBar.SuggestionProvider>())
    private val text = mutableStateOf("")
    private val hiddenSuggestions = mutableStateOf(emptySet<GroupedSuggestion>())
    private var onEditSuggestionListener: ((String) -> Unit)? = null
    private var onStopListener: (() -> Unit)? = null
    private var onSuggestionRemovedListener: ((GroupedSuggestion) -> Unit)? = null

    @Composable
    override fun Content() {
        if (providers.value.isEmpty()) {
            return
        }

        AwesomeBar(
            text = text.value,
            providers = providers.value,
            hiddenSuggestions = hiddenSuggestions.value,
            orientation = AwesomeBarOrientation.BOTTOM,
            colors =
                AwesomeBarDefaults.colors(
                    background = backgroundColor,
                    title = titleColor,
                    description = descriptionColor,
                    autocompleteIcon = descriptionColor,
                ),
            onSuggestionClicked = { suggestion ->
                suggestion.onSuggestionClicked?.invoke()
                onStopListener?.invoke()
            },
            onAutoComplete = { suggestion ->
                onEditSuggestionListener?.invoke(requireNotNull(suggestion.editSuggestion))
            },
            onScroll = { hideKeyboard() },
            onRemoveClicked = {
                onSuggestionRemovedListener?.invoke(it)
            },
            profiler = context.components.core.engine.profiler,
        )
    }

    override fun addProviders(vararg providers: AwesomeBar.SuggestionProvider) {
        val newProviders = this.providers.value.toMutableList()
        newProviders.addAll(providers)
        this.providers.value = newProviders
    }

    override fun containsProvider(provider: AwesomeBar.SuggestionProvider): Boolean =
        providers.value.any { current -> current.id == provider.id }

    override fun onInputChanged(text: String) {
        hiddenSuggestions.value = emptySet()
        this.text.value = text
    }

    override fun removeAllProviders() {
        providers.value = emptyList()
    }

    override fun removeProviders(vararg providers: AwesomeBar.SuggestionProvider) {
        val newProviders = this.providers.value.toMutableList()
        newProviders.removeAll(providers)
        this.providers.value = newProviders
    }

    override fun setOnEditSuggestionListener(listener: (String) -> Unit) {
        onEditSuggestionListener = listener
    }

    override fun setOnStopListener(listener: () -> Unit) {
        onStopListener = listener
    }

    override fun setOnRemoveSuggestionButtonClicked(listener: (GroupedSuggestion) -> Unit) {
        onSuggestionRemovedListener = listener
    }

    override fun updateHiddenSuggestions(hiddenSuggestions: Set<GroupedSuggestion>) {
        this.hiddenSuggestions.value = hiddenSuggestions
    }

    /**
     * Hide a new search suggestion.
     *
     * @param suggestion The new suggestion to hide.
     */
    fun addHiddenSuggestion(suggestion: GroupedSuggestion) {
        this.hiddenSuggestions.value += suggestion
    }
}
