// The program of the island `test-note` (TestIslands), written by hand: a browser's custom element and nobody's library.
window.notesLoaded = (window.notesLoaded || 0) + 1;

customElements.define('test-note', class extends HTMLElement {
  #area = document.createElement('textarea');
  #tone = document.createElement('i');

  connectedCallback() {
    if (this.#area.parentNode) return;
    this.append(this.#area, this.#tone);
    this.#area.addEventListener('input', () => this.dispatchEvent(new Event('input', { bubbles: true })));
    this.#area.addEventListener('keydown', event => {
      if (event.key === 'F4') this.dispatchEvent(new CustomEvent('shouted', { detail: { text: this.value.toUpperCase() } }));
    });
    // What the page has said before this program was there.
    for (const name of ['value', 'viewState', 'tone', 'readOnly']) if (Object.hasOwn(this, name)) {
      const said = this[name];
      delete this[name];
      this[name] = said;
    }
  }

  get value() { return this.#area.value; }
  set value(value) { if (value !== this.#area.value) this.#area.value = value; }
  get viewState() { return `${this.#area.selectionStart} ${this.#area.selectionEnd}`; }
  set viewState(state) { this.#area.setSelectionRange(...state.split(' ').map(Number)); }
  get tone() { return this.#tone.textContent; }
  set tone(tone) { this.#tone.textContent = tone; }
  get readOnly() { return this.#area.readOnly; }
  set readOnly(readOnly) { this.#area.readOnly = readOnly; }
  focus(options) { this.#area.focus(options); }
});
