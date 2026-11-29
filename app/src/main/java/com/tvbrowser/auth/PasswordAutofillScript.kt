package com.tvbrowser.auth

import android.webkit.JavascriptInterface

/**
 * WebView JS-to-Kotlin bridge for capturing submitted login credentials and reporting autofill.
 * Keep methods annotated with @JavascriptInterface (preserved by ProGuard).
 */
class PasswordBridge(
    private val onCredentialsSubmitted: (host: String, username: String, password: String) -> Unit,
    private val onAutofillApplied: () -> Unit
) {
    @JavascriptInterface
    fun onFormSubmitted(host: String?, username: String?, password: String?) {
        val cleanHost = host?.trim().orEmpty()
        val rawPassword = password.orEmpty()
        if (cleanHost.isEmpty() || rawPassword.isEmpty()) return
        onCredentialsSubmitted(cleanHost, username.orEmpty(), rawPassword)
    }

    @JavascriptInterface
    fun onAutofillDone() {
        onAutofillApplied()
    }
}

/**
 * Generates lightweight JS scripts for login form credential capture and React/Vue-compatible autofill.
 */
object PasswordAutofillScript {
    const val BRIDGE_NAME = "TVBPasswordBridge"

    fun escapeJsString(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\'' -> sb.append("\\'")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003C")
                '>' -> sb.append("\\u003E")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun buildCaptureScript(): String {
        return """
            (function() {
                if (window.__tvbPwCaptureInstalled) return;
                window.__tvbPwCaptureInstalled = true;

                function isVisibleInput(el) {
                    if (!el || el.disabled) return false;
                    var t = (el.type || 'text').toLowerCase();
                    if (t === 'hidden' || t === 'password' || t === 'submit' || t === 'button' || t === 'checkbox' || t === 'radio') return false;
                    var r = el.getBoundingClientRect();
                    return r.width > 0 && r.height > 0;
                }

                function findUsernameNear(pwInput) {
                    var scope = pwInput.form;
                    if (!scope) {
                        scope = pwInput.parentElement;
                        for (var d = 0; d < 4 && scope && scope.parentElement; d++) {
                            if (scope.querySelectorAll('input').length >= 2) break;
                            scope = scope.parentElement;
                        }
                    }
                    if (!scope) return '';
                    var inputs = scope.querySelectorAll('input');
                    var candidate = '';
                    for (var i = 0; i < inputs.length; i++) {
                        if (inputs[i] === pwInput) break;
                        if (isVisibleInput(inputs[i]) && inputs[i].value) {
                            candidate = inputs[i].value;
                        }
                    }
                    return candidate;
                }

                function notifyFromContainer(container) {
                    if (!container || !window.$BRIDGE_NAME) return;
                    var pwInputs = container.querySelectorAll ? container.querySelectorAll('input[type="password"]') : [];
                    for (var i = 0; i < pwInputs.length; i++) {
                        var pw = pwInputs[i].value;
                        if (pw && pw.length > 0) {
                            var user = findUsernameNear(pwInputs[i]);
                            try {
                                window.$BRIDGE_NAME.onFormSubmitted(window.location.hostname || '', user, pw);
                            } catch (e) {}
                            return;
                        }
                    }
                }

                document.addEventListener('submit', function(ev) {
                    notifyFromContainer(ev && ev.target ? ev.target : document);
                }, true);

                document.addEventListener('keydown', function(ev) {
                    if (!ev || (ev.key !== 'Enter' && ev.keyCode !== 13)) return;
                    var t = ev.target;
                    if (t && t.tagName === 'INPUT') {
                        var scope = t.form || t.closest('div,section,main,form') || document;
                        notifyFromContainer(scope);
                    }
                }, true);

                document.addEventListener('click', function(ev) {
                    var t = ev && ev.target;
                    if (!t || !t.closest) return;
                    var btn = t.closest('button, input[type="submit"], [role="button"], [class*="login" i], [class*="submit" i]');
                    if (!btn) return;
                    var scope = btn.form || btn.closest('form,div,section,main') || document;
                    notifyFromContainer(scope);
                }, true);
            })();
        """.trimIndent()
    }

    fun buildAutofillScript(username: String, password: String): String {
        val escapedUser = escapeJsString(username)
        val escapedPass = escapeJsString(password)
        return """
            (function() {
                var savedUser = '$escapedUser';
                var savedPass = '$escapedPass';
                if (!savedPass) return;

                var desc = Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value');
                var nativeSetter = desc && desc.set ? desc.set : null;

                function setVal(el, val) {
                    if (!el || !val) return false;
                    if (nativeSetter) {
                        nativeSetter.call(el, val);
                    } else {
                        el.value = val;
                    }
                    el.dispatchEvent(new Event('input', { bubbles: true }));
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    return true;
                }

                function findUsernameInput(pwInput) {
                    var scope = pwInput.form;
                    if (!scope) {
                        scope = pwInput.parentElement;
                        for (var d = 0; d < 4 && scope && scope.parentElement; d++) {
                            if (scope.querySelectorAll('input').length >= 2) break;
                            scope = scope.parentElement;
                        }
                    }
                    if (!scope) return null;
                    var inputs = scope.querySelectorAll('input');
                    var candidate = null;
                    for (var i = 0; i < inputs.length; i++) {
                        if (inputs[i] === pwInput) break;
                        var t = (inputs[i].type || 'text').toLowerCase();
                        if (!inputs[i].disabled && t !== 'hidden' && t !== 'password' && t !== 'submit' && t !== 'button' && t !== 'checkbox' && t !== 'radio') {
                            var r = inputs[i].getBoundingClientRect();
                            if (r.width > 0 && r.height > 0) candidate = inputs[i];
                        }
                    }
                    return candidate;
                }

                function tryFill() {
                    var pwInputs = document.querySelectorAll('input[type="password"]');
                    for (var i = 0; i < pwInputs.length; i++) {
                        var pwEl = pwInputs[i];
                        var r = pwEl.getBoundingClientRect();
                        if (pwEl.disabled || r.width <= 0 || r.height <= 0) continue;
                        if (pwEl.dataset.tvbFilled === '1') return true;
                        if (pwEl.value && pwEl.value.length > 0) continue;

                        if (savedUser) {
                            var userEl = findUsernameInput(pwEl);
                            if (userEl && !userEl.value) {
                                setVal(userEl, savedUser);
                            }
                        }
                        setVal(pwEl, savedPass);
                        pwEl.dataset.tvbFilled = '1';
                        try {
                            if (window.$BRIDGE_NAME) window.$BRIDGE_NAME.onAutofillDone();
                        } catch (e) {}
                        return true;
                    }
                    return false;
                }

                if (tryFill()) return;
                if (typeof MutationObserver === 'function') {
                    var root = document.body || document.documentElement;
                    if (!root) return;
                    var obs = new MutationObserver(function() {
                        if (tryFill()) {
                            obs.disconnect();
                        }
                    });
                    obs.observe(root, { childList: true, subtree: true });
                    setTimeout(function() { obs.disconnect(); }, 15000);
                }
            })();
        """.trimIndent()
    }
}
