// Setup page: config.json is edited as plain text. Every change is checked by the server (POST /setup/validate),
// which runs exactly the rules loadConfig() applies at startup, so no second copy of those rules lives in the
// browser. The server stores nothing; files are read with File.text() and saved as Blob downloads.
(() => {
  const $ = (selector) => document.querySelector(selector);
  const json = $('#json');
  const VALIDATE_DEBOUNCE_MS = 300;
  let validateTimer = null;
  // Bumped on every change: only the answer for the current draft is shown, so a late answer for an older
  // draft can never unlock Download/Copy for text the server has not checked.
  let draft = 0;

  function lockOutput(locked) {
    $('#download').disabled = locked;
    $('#copy').disabled = locked;
  }

  function changed() {
    lockOutput(true);
    $('#issues').className = '';
    $('#issues').textContent = 'Checking…';
    const current = ++draft;
    clearTimeout(validateTimer);
    validateTimer = setTimeout(() => validate(current), VALIDATE_DEBOUNCE_MS);
  }

  async function validate(current) {
    const issues = await fetch('/setup/validate', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: json.value })
      .then((response) => (response.ok ? response.json().then((body) => body.issues) : Promise.reject(new Error(`server answered ${response.status}`))))
      .catch((error) => [`Could not check this configuration: ${error.message}. Is Argos still reachable?`]);
    if (current !== draft) return;
    showIssues(issues);
  }

  function showIssues(issues) {
    const box = $('#issues');
    box.className = issues.length === 0 ? 'ok' : 'error';
    if (issues.length === 0) {
      box.textContent = 'No problems found – the file is ready for Argos.';
    } else {
      const list = document.createElement('ul');
      issues.forEach((issue) => list.append(Object.assign(document.createElement('li'), { textContent: issue })));
      box.replaceChildren(`${issues.length} ${issues.length === 1 ? 'problem' : 'problems'} to fix before the file can be downloaded:`, list);
    }
    lockOutput(issues.length > 0);
  }

  function setFileStatus(text, isError = false) {
    $('#fileStatus').textContent = text;
    $('#fileStatus').className = isError ? 'error' : 'muted';
  }

  function setText(text, status, isError = false) {
    json.value = text;
    setFileStatus(status, isError);
    changed();
  }

  function loadExample() {
    fetch('/setup/example.json')
      .then((response) => (response.ok ? response.text() : Promise.reject(new Error(`server answered ${response.status}`))))
      .then((text) => setText(text, 'Example loaded – replace the values with your own.'),
        (error) => setText('', `Could not load the example: ${error.message}`, true));
  }

  json.addEventListener('input', changed);

  $('#example').addEventListener('click', () => {
    const confirmed = json.value.trim() === '' || confirm('Replace the current text with the example?');
    if (confirmed) loadExample();
  });

  $('#upload').addEventListener('change', (event) => {
    const file = event.target.files[0];
    event.target.value = '';
    if (file === undefined) return;
    file.text().then((text) => setText(text, `Loaded ${file.name}.`),
      (error) => setFileStatus(`${file.name} could not be read: ${error.message}`, true));
  });

  $('#download').addEventListener('click', () => {
    const url = URL.createObjectURL(new Blob([json.value], { type: 'application/json' }));
    const link = Object.assign(document.createElement('a'), { href: url, download: 'config.json' });
    document.body.append(link);
    link.click();
    link.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
  });

  $('#copy').addEventListener('click', async () => {
    // navigator.clipboard only exists in secure contexts; plain http on a server needs the selection fallback
    let copied = navigator.clipboard ? await navigator.clipboard.writeText(json.value).then(() => true, () => false) : false;
    if (copied === false) {
      json.select();
      copied = document.execCommand('copy');
    }
    $('#copyStatus').textContent = copied ? 'Copied.' : 'Copying failed – select the text and copy it manually.';
    setTimeout(() => { $('#copyStatus').textContent = ''; }, 4000);
  });

  loadExample();
})();
