package com.m57.hermescontrol.career

import kotlinx.serialization.json.JsonPrimitive

/** JSON strings are JavaScript literals. Escape the two Unicode line separators as well. */
internal fun careerBrowserJsString(value: String): String =
    JsonPrimitive(value).toString().replace("\u2028", "\\u2028").replace("\u2029", "\\u2029")

internal fun careerBrowserFillScript(
    origin: String,
    credentials: CareerBrowserCredentials,
    overwrite: Boolean,
): String =
    """
    ((origin, login, password, overwrite) => {
      if (window.location.origin !== origin) return false;

      function visible(element) {
        const rect = element.getBoundingClientRect();
        const win = element.ownerDocument.defaultView;
        if (!rect.width || !rect.height || win.getComputedStyle(element).visibility !== 'visible') return false;
        for (let node = element; node; node = node.parentElement) {
          if (win.getComputedStyle(node).opacity === '0') return false;
        }
        return true;
      }

      function available(input) {
        return !input.matches(':disabled, [readonly]') && visible(input);
      }

      function loginField(input) {
        return ['text', 'email', 'tel'].includes(input.type) &&
          !input.matches('[autocomplete~="one-time-code"], [role="searchbox"]');
      }

      function precedingLogin(doc, inputs, pass) {
        const preceding = inputs.filter(input =>
          loginField(input) && (input.compareDocumentPosition(pass) & Node.DOCUMENT_POSITION_FOLLOWING)).reverse();
        if (pass.form) return preceding.find(input => input.form === pass.form);

        for (let parent = pass.parentElement; parent; parent = parent.parentElement) {
          const match = preceding.find(input => !input.form && parent.contains(input));
          if (match || parent === doc.body) return match;
        }
      }

      function sameOriginDocument(doc) {
        return doc.location.origin === origin || ['about:blank', 'about:srcdoc'].includes(doc.URL);
      }

      function documents(doc) {
        const result = [doc];
        for (const frame of doc.querySelectorAll('iframe')) {
          try {
            const child = frame.contentDocument;
            if (visible(frame) && child && sameOriginDocument(child)) {
              result.push(...documents(child));
            }
          } catch (_) {}
        }
        return result;
      }

      function fill(input, value) {
        if (!input || !input.isConnected || (!overwrite && input.value)) return false;
        const win = input.ownerDocument.defaultView;
        if (!sameOriginDocument(input.ownerDocument)) return false;
        const setter = Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value').set;
        setter.call(input, value);
        input.dispatchEvent(new win.Event('input', {bubbles: true, composed: true}));
        input.dispatchEvent(new win.Event('change', {bubbles: true}));
        return true;
      }

      let identifiers = [];
      for (const doc of documents(document)) {
        const inputs = Array.from(doc.querySelectorAll('input')).filter(available);
        const pass = inputs.find(input => input.type === 'password' &&
          !input.matches('[autocomplete~="new-password"]'));
        if (pass) {
          const id = precedingLogin(doc, inputs, pass);
          const idFilled = fill(id, login);
          return fill(pass, password) || idFilled;
        }
        identifiers.push(...inputs.filter(loginField));
      }

      // On an ID-only step prefer a declared username, then an unambiguous identifier.
      const declared = identifiers.filter(input => input.matches('[autocomplete~="username"]'));
      const candidates = declared.length ? declared : identifiers;
      return candidates.length === 1 && fill(candidates[0], login);
    })(
      ${careerBrowserJsString(origin)},
      ${careerBrowserJsString(credentials.loginId.concatToString())},
      ${careerBrowserJsString(credentials.password.concatToString())},
      $overwrite
    )
    """.trimIndent()
