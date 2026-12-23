// The island `office-stars`: one to five stars, of which the user clicks one. A page's field needs no more than a `value`, and an
// `input` when the user has changed it.
customElements.define('office-stars', class extends HTMLElement {
  #value = '';
  #isFixed = false;

  connectedCallback() {
    if (!this.firstChild) for (let number = 1; number <= 5; number++) {
      const star = document.createElement('button');
      star.type = 'button';
      star.setAttribute('aria-label', `${number} of 5 stars`);
      star.addEventListener('click', () => {
        if (this.#isFixed) return;
        this.value = this.#value === `${number}` ? '' : `${number}`;
        this.dispatchEvent(new Event('input', { bubbles: true }));
      });
      this.append(star);
    }
    // The page may have been faster than this program: what it has set by then is no more than a member of the element.
    for (const name of ['value', 'readOnly']) if (Object.hasOwn(this, name)) {
      const said = this[name];
      delete this[name];
      this[name] = said;
    }
    this.#show();
  }

  get value() { return this.#value; }
  set value(value) { this.#value = value ?? ''; this.#show(); }
  get readOnly() { return this.#isFixed; }
  set readOnly(isFixed) { this.#isFixed = !!isFixed; }

  #show() { [...this.children].forEach((star, index) => { star.textContent = index < Number(this.#value) ? '★' : '☆'; }); }
});
