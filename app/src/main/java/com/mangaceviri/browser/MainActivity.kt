package com.mangaceviri.browser

import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.mangaceviri.browser.databinding.ActivityMainBinding
import com.mangaceviri.browser.databinding.DialogExtensionPopupBinding
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var runtime: GeckoRuntime

    private data class BrowserTab(
        val session: GeckoSession,
        var url: String = "",
        var title: String = "Yeni Sekme",
        var canGoBack: Boolean = false
    )

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = -1

    private var installedExtension: WebExtension? = null
    private var defaultAction: WebExtension.Action? = null
    private var popupDialog: BottomSheetDialog? = null
    private var popupSession: GeckoSession? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        runtime = (application as MangaBrowserApp).geckoRuntime

        setupToolbar()
        setupBackNavigation()
        installMangaExtension()

        val initialTab = createNewTab(switchToIt = true)
        initialTab.session.loadUri("https://mangadex.org")

        UpdateChecker(this, "gitlihub0", "deneme").checkForUpdates()
    }

    private fun setupToolbar() {
        binding.btnBack.setOnClickListener {
            currentTab()?.session?.goBack()
        }

        binding.btnReload.setOnClickListener {
            currentTab()?.session?.reload()
        }

        binding.urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                loadUrlFromInput()
                true
            } else {
                false
            }
        }

        binding.btnExtension.setOnClickListener {
            val action = defaultAction
            if (action != null) {
                action.click()
            } else {
                Toast.makeText(this, "Eklenti yükleniyor, birkaç saniye bekleyin...", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnTabs.setOnClickListener {
            showTabsDialog()
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val tab = currentTab()
                if (tab != null && tab.canGoBack) {
                    tab.session.goBack()
                } else if (tabs.size > 1) {
                    closeTab(activeTabIndex)
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun installMangaExtension() {
        runtime.webExtensionController
            .installBuiltIn("resource://android/assets/extensions/libre-manga/")
            .accept(
                { extension ->
                    if (extension != null) {
                        installedExtension = extension
                        attachExtensionDelegates(extension)
                    }
                },
                { error ->
                    Toast.makeText(this, "Eklenti hatası: ${error?.message}", Toast.LENGTH_LONG).show()
                }
            )
    }

    private fun attachExtensionDelegates(extension: WebExtension) {
        extension.setActionDelegate(object : WebExtension.ActionDelegate {
            override fun onBrowserAction(
                ext: WebExtension,
                session: GeckoSession?,
                action: WebExtension.Action
            ) {
                if (session == null || session == currentTab()?.session) {
                    defaultAction = action
                }
            }

            override fun onTogglePopup(
                ext: WebExtension,
                action: WebExtension.Action
            ): GeckoResult<GeckoSession> = openExtensionPopup()

            override fun onOpenPopup(
                ext: WebExtension,
                action: WebExtension.Action
            ): GeckoResult<GeckoSession> = openExtensionPopup()
        })

        extension.setTabDelegate(object : WebExtension.TabDelegate {
            override fun onNewTab(
                source: WebExtension,
                createDetails: WebExtension.CreateTabDetails
            ): GeckoResult<GeckoSession> {
                val shouldActivate = createDetails.active != false
                val newTab = createNewTab(switchToIt = shouldActivate)
                return GeckoResult.fromValue(newTab.session)
            }
        })
    }

    private fun openExtensionPopup(): GeckoResult<GeckoSession> {
        closePopup()

        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .build()
        )
        session.open(runtime)
        popupSession = session

        val dialogBinding = DialogExtensionPopupBinding.inflate(layoutInflater)
        dialogBinding.popupGeckoView.setSession(session)

        val dialog = BottomSheetDialog(this)
        dialog.setContentView(dialogBinding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnDismissListener {
            dialogBinding.popupGeckoView.releaseSession()
            popupSession?.close()
            popupSession = null
            popupDialog = null
        }

        dialogBinding.btnClosePopup.setOnClickListener {
            dialog.dismiss()
        }

        popupDialog = dialog
        dialog.show()

        return GeckoResult.fromValue(session)
    }

    private fun closePopup() {
        popupDialog?.dismiss()
        popupDialog = null
    }

    private fun createNewTab(switchToIt: Boolean): BrowserTab {
        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(false)
            .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
            .build()

        val session = GeckoSession(settings)
        val tab = BrowserTab(session)

        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                s: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                tab.url = url.orEmpty()
                if (currentTab() == tab && !binding.urlInput.hasFocus()) {
                    binding.urlInput.setText(tab.url)
                }
            }

            override fun onCanGoBack(s: GeckoSession, canGoBack: Boolean) {
                tab.canGoBack = canGoBack
                if (currentTab() == tab) {
                    binding.btnBack.alpha = if (canGoBack) 1.0f else 0.4f
                }
            }
        }

        session.progressDelegate = object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(s: GeckoSession, progress: Int) {
                if (currentTab() != tab) return
                binding.progressBar.progress = progress
                binding.progressBar.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
            }
        }

        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onTitleChange(s: GeckoSession, title: String?) {
                if (!title.isNullOrBlank()) {
                    tab.title = title
                }
            }
        }

        session.open(runtime)
        tabs.add(tab)
        updateTabsBadge()

        if (switchToIt) {
            switchToTab(tabs.lastIndex)
        }
        return tab
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return

        currentTab()?.let { oldTab ->
            runtime.webExtensionController.setTabActive(oldTab.session, false)
        }

        activeTabIndex = index
        val activeTab = tabs[index]
        binding.geckoView.setSession(activeTab.session)
        runtime.webExtensionController.setTabActive(activeTab.session, true)

        binding.urlInput.setText(activeTab.url)
        binding.btnBack.alpha = if (activeTab.canGoBack) 1.0f else 0.4f
        updateTabsBadge()
    }

    private fun closeTab(index: Int) {
        if (index !in tabs.indices) return
        val removed = tabs.removeAt(index)
        runtime.webExtensionController.setTabActive(removed.session, false)
        removed.session.close()

        if (tabs.isEmpty()) {
            createNewTab(switchToIt = true)
        } else {
            val nextIndex = index.coerceAtMost(tabs.lastIndex)
            switchToTab(nextIndex)
        }
        updateTabsBadge()
    }

    private fun showTabsDialog() {
        val items = tabs.mapIndexed { idx, tab ->
            val prefix = if (idx == activeTabIndex) "● " else ""
            "$prefix${tab.title.take(40)}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Sekmeler (${tabs.size})")
            .setItems(items) { _, which -> switchToTab(which) }
            .setPositiveButton("Yeni Sekme") { _, _ -> createNewTab(switchToIt = true) }
            .setNegativeButton("Aktif Sekmeyi Kapat") { _, _ ->
                if (tabs.size > 1) closeTab(activeTabIndex)
            }
            .show()
    }

    private fun loadUrlFromInput() {
        val raw = binding.urlInput.text.toString().trim()
        if (raw.isEmpty()) return

        val url = when {
            raw.startsWith("http://") || raw.startsWith("https://") || raw.startsWith("moz-extension://") -> raw
            raw.contains(".") && !raw.contains(" ") -> "https://$raw"
            else -> "https://www.google.com/search?q=${raw.replace(" ", "+")}"
        }

        currentTab()?.session?.loadUri(url)
        binding.urlInput.clearFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.urlInput.windowToken, 0)
    }

    private fun currentTab(): BrowserTab? = tabs.getOrNull(activeTabIndex)

    private fun updateTabsBadge() {
        binding.btnTabs.text = tabs.size.toString()
    }

    override fun onDestroy() {
        closePopup()
        binding.geckoView.releaseSession()
        tabs.forEach { it.session.close() }
        super.onDestroy()
    }
}
