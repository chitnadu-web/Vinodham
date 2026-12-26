"use strict";

const SUPABASE_URL = "https://nwktssfkyqtxgqmthpwe.supabase.co";
const SUPABASE_KEY = "sb_publishable_5N8VegFrTnU5_BHBWXt7bQ_9EhIWvd9";
const db = supabase.createClient(SUPABASE_URL, SUPABASE_KEY);

const TABS = {
  pins: "PINs & Users",
  live_cs: "Live TV – CloudStream",
  live_m3u: "Live TV – M3U Playlists",
  movies_cs: "Movies – CloudStream",
  updates: "App Updates",
};

const PAGE_SIZE = 15;

let session = null;
let tab = "pins";
let data = {
  pins: [],
  devices: [],
  grants: [],
  countries: [],
  playlists: [],
  repos: [],
  plugins: [],
  reportedProviders: [],
  updates: [],
  config: null,
};

const ui = {
  pinSearch: "",
  pinStatus: "all",
  pinSort: "created_desc",
  pinPage: 1,
  selectedPinId: null,
  pinDirty: false,
  editLiveRepoId: null,
  editMovieRepoId: null,
  editPlaylistId: null,
  editCountryId: null,
};

const main = document.getElementById("main");
const tabsEl = document.getElementById("tabs");
const modalRoot = document.getElementById("modal-root");
const toastEl = document.getElementById("toast");
const signoutBtn = document.getElementById("signout");
const logsBtn = document.getElementById("logs-btn");
const adminEmailEl = document.getElementById("admin-email");

// Safe DOM builder — text is always attached as text nodes (prevents XSS).
function h(tag, attrs, ...children) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === null || v === undefined || v === false) continue;
    if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === "className") node.className = v;
    else if (k in node && k !== "list") node[k] = v;
    else node.setAttribute(k, String(v));
  }
  for (const child of children.flat(Infinity)) {
    if (child !== null && child !== undefined && child !== false) {
      node.append(child instanceof Node ? child : document.createTextNode(String(child)));
    }
  }
  return node;
}

const badge = (text, tone = "") => h("span", { className: "badge" + (tone ? " " + tone : "") }, text);
const field = (label, input) => h("label", { className: "field" }, label, input);
const fmtDate = (iso) => (iso ? new Date(iso).toLocaleDateString() : "Never");
const fmtDateTime = (iso) => (iso ? new Date(iso).toLocaleString() : "Never");

let toastTimer;
function toast(msg, tone = "ok") {
  toastEl.textContent = msg;
  toastEl.className = "toast " + (tone === "error" ? "error" : "ok");
  toastEl.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { toastEl.hidden = true; }, tone === "error" ? 8000 : 4000);
}

function closeModal() {
  modalRoot.replaceChildren();
}

function openModal(content, wide = false) {
  const backdrop = h("div", {
    className: "modal-backdrop",
    onclick: (e) => { if (e.target === backdrop) closeModal(); },
  }, h("div", { className: "modal" + (wide ? " modal-wide" : "") }, content));
  modalRoot.replaceChildren(backdrop);
}

function confirmDialog(title, message, confirmLabel, onConfirm) {
  openModal(h("div", {},
    h("h2", {}, title),
    h("p", { className: "muted" }, message),
    h("div", { className: "actions actions-end mt-md" },
      h("button", { type: "button", className: "btn-ghost", onclick: closeModal }, "Cancel"),
      h("button", {
        type: "button",
        className: "btn-danger",
        onclick: async (e) => {
          e.currentTarget.disabled = true;
          try { await onConfirm(); closeModal(); }
          catch (err) { toast(err.message || String(err), "error"); e.currentTarget.disabled = false; }
        },
      }, confirmLabel),
    ),
  ));
}

function showOneTimePinModal(title, pinValue) {
  openModal(h("div", {},
    h("h2", {}, title),
    h("p", { className: "muted" }, "Copy this 6-digit PIN now. It is one-way bcrypt hashed in Supabase and can never be viewed again."),
    h("div", { className: "pin-reveal mono" }, pinValue),
    h("div", { className: "actions actions-end mt-sm" },
      h("button", {
        type: "button",
        onclick: async () => {
          try { await navigator.clipboard.writeText(pinValue); toast("PIN copied to clipboard."); }
          catch { toast("Copy failed — please record the PIN manually.", "error"); }
        },
      }, "Copy PIN"),
      h("button", { type: "button", className: "btn-primary", onclick: closeModal }, "I've saved it"),
    ),
  ));
}

async function run(query) {
  const { data: rows, error } = await query;
  if (error) throw new Error(error.message);
  return rows;
}

function action(fn) {
  return async (event) => {
    event.preventDefault();
    const btn = event.submitter || event.currentTarget;
    if (btn) btn.disabled = true;
    try { await fn(); }
    catch (err) { toast(err.message || String(err), "error"); }
    finally { if (btn) btn.disabled = false; }
  };
}

async function audit(actionName, resourceType, resourceId = "", before = null, after = null) {
  try {
    await db.rpc("vin_admin_log_audit", {
      p_action: actionName,
      p_resource_type: resourceType,
      p_resource_id: String(resourceId || ""),
      p_before: before,
      p_after: after,
    });
  } catch { /* non-fatal if migration 009 audit table not yet applied */ }
}

async function bumpCatalog() {
  try { await db.rpc("vin_bump_catalog_version"); } catch { /* ignore */ }
}

async function testUrlServerSide(url, mode, extra = {}) {
  const { data: sess } = await db.auth.getSession();
  const token = sess?.session?.access_token;
  if (!token) throw new Error("Session expired. Please sign in again.");
  const resp = await fetch(`${SUPABASE_URL}/functions/v1/admin-test-url`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      "Authorization": `Bearer ${token}`,
      "apikey": SUPABASE_KEY,
    },
    body: JSON.stringify({ url, mode, ...extra }),
  });
  const body = await resp.json().catch(() => ({ ok: false, error: `HTTP ${resp.status}` }));
  if (!resp.ok && !body.error) body.error = `HTTP ${resp.status}`;
  return body;
}

async function reload() {
  const [pins, devices, grants, countries, playlists, repos, plugins, reportedProviders, updates, config] = await Promise.all([
    run(db.from("vin_pins").select("id,user_name,note,enabled,expires_at,max_devices,strict_permissions,created_at,updated_at").order("created_at", { ascending: false })),
    run(db.from("vin_devices").select("*").order("last_login", { ascending: false })),
    run(db.from("vin_pin_grants").select("*").order("sort_order", { ascending: true })),
    run(db.from("vin_countries").select("*").order("sort_order", { ascending: true }).order("name")),
    run(db.from("vin_playlists").select("*").order("name")),
    run(db.from("vin_repos").select("*").order("name")),
    run(db.from("vin_plugins").select("*").order("display_name")).catch(() => []),
    run(db.from("vin_reported_providers").select("*").order("display_name")).catch(() => []),
    run(db.from("vin_app_updates").select("*").order("abi")).catch(() => []),
    run(db.from("vin_global_config").select("*").eq("id", 1)).catch(() => []),
  ]);
  data = {
    pins,
    devices,
    grants,
    countries,
    playlists,
    repos,
    plugins,
    reportedProviders,
    updates,
    config: config[0] || {
      live_categories: ["Telugu", "Hindi", "English", "Sports", "Tamil", "Malayalam", "Kannada"],
      movie_categories: ["Telugu Movies", "Hindi Movies", "Tamil Movies", "Kannada Movies", "Malayalam Movies", "English Movies"],
      default_languages: ["Telugu", "Hindi", "Tamil", "Kannada", "Malayalam", "English"],
    },
  };
}

async function refreshAndRender(msg) {
  await reload();
  render();
  if (msg) toast(msg, "ok");
}

function pinStatusOf(pin) {
  if (!pin.enabled) return "disabled";
  if (pin.expires_at && new Date(pin.expires_at) < new Date()) return "expired";
  return "active";
}

function healthBadge(status, lastError) {
  if (status === "ok" || status === "healthy") return badge("Healthy", "ok");
  if (status === "error" || status === "failed") return h("span", { title: lastError || "Check failed" }, badge("Unavailable", "bad"));
  return badge("Untested", "warn");
}

/* ============================================================================
 * TAB 1 — PINS & USERS (Default Landing Page)
 * ============================================================================ */
function renderPinsTab() {
  const activeCount = data.pins.filter((p) => pinStatusOf(p) === "active").length;
  const disabledOrExpired = data.pins.length - activeCount;
  const activeDevices = data.devices.filter((d) => d.active).length;
  const unhealthySources =
    data.repos.filter((r) => r.enabled && r.last_status === "error").length +
    data.playlists.filter((p) => p.enabled && p.last_status === "error").length;

  const stats = h("div", { className: "stats-grid" },
    h("div", { className: "stat-card" }, h("div", { className: "stat-label" }, "Total PINs"), h("div", { className: "stat-value" }, data.pins.length)),
    h("div", { className: "stat-card" }, h("div", { className: "stat-label" }, "Active PINs"), h("div", { className: "stat-value stat-ok" }, activeCount)),
    h("div", { className: "stat-card" }, h("div", { className: "stat-label" }, "Disabled / Expired"), h("div", { className: "stat-value stat-warn" }, disabledOrExpired)),
    h("div", { className: "stat-card" }, h("div", { className: "stat-label" }, "Active Devices"), h("div", { className: "stat-value" }, activeDevices)),
    h("div", { className: "stat-card" }, h("div", { className: "stat-label" }, "Source Warnings"), h("div", { className: "stat-value " + (unhealthySources > 0 ? "stat-bad" : "stat-ok") }, unhealthySources)),
  );

  // If editing a specific PIN, render the unified PIN & Permissions editor
  if (ui.selectedPinId) {
    const pin = data.pins.find((p) => p.id === ui.selectedPinId);
    if (pin) return [stats, renderPinEditor(pin)];
    ui.selectedPinId = null;
  }

  // Filter, search, sort, paginate
  const q = ui.pinSearch.trim().toLowerCase();
  let rows = data.pins.filter((p) => {
    const st = pinStatusOf(p);
    if (ui.pinStatus !== "all" && st !== ui.pinStatus) return false;
    if (!q) return true;
    return (p.user_name || "").toLowerCase().includes(q) || (p.note || "").toLowerCase().includes(q) || p.id.toLowerCase().includes(q);
  });

  rows.sort((a, b) => {
    if (ui.pinSort === "name_asc") return (a.user_name || "").localeCompare(b.user_name || "");
    if (ui.pinSort === "expiry_asc") return (a.expires_at || "9999").localeCompare(b.expires_at || "9999");
    if (ui.pinSort === "devices_desc") {
      const da = data.devices.filter((d) => d.pin_id === a.id && d.active).length;
      const dbCount = data.devices.filter((d) => d.pin_id === b.id && d.active).length;
      return dbCount - da;
    }
    return new Date(b.created_at) - new Date(a.created_at);
  });

  const totalPages = Math.max(1, Math.ceil(rows.length / PAGE_SIZE));
  if (ui.pinPage > totalPages) ui.pinPage = totalPages;
  const pageRows = rows.slice((ui.pinPage - 1) * PAGE_SIZE, ui.pinPage * PAGE_SIZE);

  const searchInput = h("input", {
    type: "search",
    placeholder: "Search by user name or notes…",
    value: ui.pinSearch,
    oninput: (e) => { ui.pinSearch = e.target.value; ui.pinPage = 1; render(); },
  });
  const statusSelect = h("select", {
    value: ui.pinStatus,
    onchange: (e) => { ui.pinStatus = e.target.value; ui.pinPage = 1; render(); },
  },
    h("option", { value: "all" }, "All statuses"),
    h("option", { value: "active" }, "Active"),
    h("option", { value: "disabled" }, "Disabled"),
    h("option", { value: "expired" }, "Expired"),
  );
  const sortSelect = h("select", {
    value: ui.pinSort,
    onchange: (e) => { ui.pinSort = e.target.value; render(); },
  },
    h("option", { value: "created_desc" }, "Sort: Newest"),
    h("option", { value: "name_asc" }, "Sort: User Name A–Z"),
    h("option", { value: "expiry_asc" }, "Sort: Expiry Date"),
    h("option", { value: "devices_desc" }, "Sort: Active Devices"),
  );

  const table = h("div", { className: "table-wrap" },
    h("table", {},
      h("thead", {}, h("tr", {},
        h("th", {}, "User Name"),
        h("th", {}, "PIN"),
        h("th", {}, "Status"),
        h("th", {}, "Expiry"),
        h("th", {}, "Devices"),
        h("th", {}, "Countries"),
        h("th", {}, "Languages"),
        h("th", {}, "Sources"),
        h("th", {}, "Created"),
        h("th", {}, "Actions"),
      )),
      h("tbody", {},
        pageRows.length === 0
          ? h("tr", {}, h("td", { colSpan: 10, className: "muted" }, "No PINs match the current filter."))
          : pageRows.map((p) => {
              const st = pinStatusOf(p);
              const devCount = data.devices.filter((d) => d.pin_id === p.id && d.active).length;
              const pGrants = data.grants.filter((g) => g.pin_id === p.id);
              const countries = pGrants.filter((g) => g.kind === "country").map((g) => g.value);
              const langs = pGrants.filter((g) => g.kind === "language").map((g) => g.value);
              const liveSrc = pGrants.filter((g) => g.kind === "live_repo" || g.kind === "playlist").length;
              const movieSrc = pGrants.filter((g) => g.kind === "movie_repo").length;

              return h("tr", {},
                h("td", {},
                  h("strong", {}, p.user_name || "Unnamed User"),
                  p.note ? h("div", { className: "muted" }, p.note) : null,
                ),
                h("td", { className: "mono" }, "••••••"),
                h("td", {}, st === "active" ? badge("Active", "ok") : st === "expired" ? badge("Expired", "warn") : badge("Disabled", "bad")),
                h("td", {}, fmtDate(p.expires_at)),
                h("td", {}, `${devCount} / ${p.max_devices}`),
                h("td", {}, countries.length ? countries.join(", ") : (p.strict_permissions ? badge("None", "warn") : "All (legacy)")),
                h("td", {}, langs.length ? langs.join(", ") : (p.strict_permissions ? "—" : "All")),
                h("td", {}, p.strict_permissions ? `${liveSrc} Live · ${movieSrc} Movies` : badge("Legacy open", "warn")),
                h("td", {}, fmtDate(p.created_at)),
                h("td", {}, h("div", { className: "actions" },
                  h("button", { type: "button", className: "btn-sm btn-primary", onclick: () => { ui.selectedPinId = p.id; ui.pinDirty = false; render(); } }, "Edit"),
                  h("button", {
                    type: "button",
                    className: "btn-sm",
                    onclick: action(async () => {
                      await run(db.from("vin_pins").update({ enabled: !p.enabled, updated_at: new Date().toISOString() }).eq("id", p.id));
                      await audit(p.enabled ? "pin_disable" : "pin_enable", "vin_pins", p.id, { enabled: p.enabled }, { enabled: !p.enabled });
                      await bumpCatalog();
                      await refreshAndRender(p.enabled ? "PIN disabled." : "PIN enabled.");
                    }),
                  }, p.enabled ? "Disable" : "Enable"),
                  h("button", {
                    type: "button",
                    className: "btn-sm",
                    onclick: () => openResetPinModal(p),
                  }, "Reset PIN"),
                  h("button", {
                    type: "button",
                    className: "btn-sm btn-danger",
                    onclick: () => confirmDialog("Delete PIN?", `Permanently delete ${p.user_name || "this user"} and revoke all active devices?`, "Delete PIN", async () => {
                      await run(db.from("vin_pins").delete().eq("id", p.id));
                      await audit("pin_delete", "vin_pins", p.id, { user_name: p.user_name }, null);
                      await bumpCatalog();
                      await refreshAndRender("PIN deleted.");
                    }),
                  }, "Delete"),
                )),
              );
            }),
      ),
    ),
  );

  const pager = h("div", { className: "pagination" },
    h("span", {}, `Showing ${pageRows.length} of ${rows.length} PINs (Page ${ui.pinPage} of ${totalPages})`),
    h("div", { className: "actions" },
      h("button", { type: "button", className: "btn-sm", disabled: ui.pinPage <= 1, onclick: () => { ui.pinPage--; render(); } }, "Previous"),
      h("button", { type: "button", className: "btn-sm", disabled: ui.pinPage >= totalPages, onclick: () => { ui.pinPage++; render(); } }, "Next"),
    ),
  );

  const card = h("section", { className: "card" },
    h("div", { className: "card-head" },
      h("div", {},
        h("h2", {}, "PINs & Users"),
        h("p", { className: "muted" }, "PINs are one-way bcrypt hashed and never stored or displayed in plaintext."),
      ),
      h("button", { type: "button", className: "btn-primary", onclick: openCreatePinModal }, "+ Create PIN"),
    ),
    h("div", { className: "toolbar" }, searchInput, statusSelect, sortSelect),
    table,
    pager,
  );

  return [stats, card];
}

function openCreatePinModal() {
  const userName = h("input", { placeholder: "e.g. Ravi Kumar", required: true, maxLength: 120 });
  const customPin = h("input", { placeholder: "Leave blank to auto-generate 6-digit PIN", pattern: "[0-9]{6}", maxLength: 6 });
  const maxDevices = h("input", { type: "number", min: 1, max: 50, value: 1, required: true });
  const expiresAt = h("input", { type: "date" });
  const note = h("input", { placeholder: "Optional admin notes", maxLength: 300 });
  const enabled = h("input", { type: "checkbox", checked: true });

  openModal(h("form", {
    onsubmit: action(async () => {
      const res = await run(db.rpc("vin_admin_create_pin", {
        p_user_name: userName.value.trim(),
        p_note: note.value.trim(),
        p_max_devices: Number(maxDevices.value) || 1,
        p_expires_at: expiresAt.value ? new Date(expiresAt.value + "T23:59:59Z").toISOString() : null,
        p_enabled: enabled.checked,
        p_custom_pin: customPin.value.trim() || null,
      }));
      await reload();
      ui.selectedPinId = res.id;
      render();
      showOneTimePinModal("PIN Created — Save Now", res.pin);
    }),
  },
    h("h2", {}, "Create New PIN"),
    h("p", { className: "muted" }, "After creation, you'll immediately configure this user's explicit Live TV & Movies permissions."),
    h("div", { className: "row mt-sm" },
      field("User Name *", userName),
      field("Custom 6-Digit PIN (optional)", customPin),
    ),
    h("div", { className: "row" },
      field("Device Limit *", maxDevices),
      field("Expiry Date (optional)", expiresAt),
    ),
    h("div", { className: "row" }, field("Admin Notes", note)),
    h("label", { className: "check-pill" }, enabled, "Enabled immediately"),
    h("div", { className: "actions actions-end mt-md" },
      h("button", { type: "button", className: "btn-ghost", onclick: closeModal }, "Cancel"),
      h("button", { type: "submit", className: "btn-primary" }, "Create PIN"),
    ),
  ));
}

function openResetPinModal(pin) {
  const customPin = h("input", { placeholder: "Leave blank to auto-generate", pattern: "[0-9]{6}", maxLength: 6 });
  const revokeDevices = h("input", { type: "checkbox", checked: true });

  openModal(h("form", {
    onsubmit: action(async () => {
      const res = await run(db.rpc("vin_admin_reset_pin", {
        p_pin_id: pin.id,
        p_custom_pin: customPin.value.trim() || null,
        p_revoke_devices: revokeDevices.checked,
      }));
      await reload();
      render();
      showOneTimePinModal(`New PIN for ${pin.user_name || "User"}`, res.pin);
    }),
  },
    h("h2", {}, `Reset PIN — ${pin.user_name || "User"}`),
    h("p", { className: "muted" }, "Generates a new hashed PIN. The old PIN immediately stops working."),
    h("div", { className: "row mt-sm" }, field("Custom 6-Digit PIN (optional)", customPin)),
    h("label", { className: "check-pill" }, revokeDevices, "Also deactivate all currently signed-in devices"),
    h("div", { className: "actions actions-end mt-md" },
      h("button", { type: "button", className: "btn-ghost", onclick: closeModal }, "Cancel"),
      h("button", { type: "submit", className: "btn-primary" }, "Regenerate PIN"),
    ),
  ));
}

function renderPinEditor(pin) {
  const pGrants = data.grants.filter((g) => g.pin_id === pin.id);
  const byKind = (k) => new Set(pGrants.filter((g) => g.kind === k).map((g) => g.value));

  const state = {
    user_name: pin.user_name || "",
    note: pin.note || "",
    enabled: !!pin.enabled,
    max_devices: pin.max_devices || 1,
    expires_at: pin.expires_at ? pin.expires_at.slice(0, 10) : "",
    countries: byKind("country"),
    languages: byKind("language"),
    categories: byKind("category"),
    playlists: byKind("playlist"),
    live_repos: byKind("live_repo"),
    live_plugins: byKind("live_plugin"),
    movie_repos: byKind("movie_repo"),
    movie_plugins: byKind("movie_plugin"),
    movie_languages: byKind("movie_language"),
    movie_categories: byKind("movie_category"),
  };

  const enabledCountries = data.countries.filter((c) => c.enabled);
  const enabledLiveRepos = data.repos.filter((r) => r.enabled && (r.repo_type || "live") === "live");
  const enabledMovieRepos = data.repos.filter((r) => r.enabled && r.repo_type === "movies");
  const enabledPlaylists = data.playlists.filter((p) => p.enabled);
  const enabledLivePlugins = data.plugins.filter((pl) => pl.enabled && pl.assignable && pl.plugin_type === "live");
  const enabledMoviePlugins = data.plugins.filter((pl) => pl.enabled && pl.assignable && pl.plugin_type === "movies");
  const liveCategories = data.config?.live_categories || [];
  const movieCategories = data.config?.movie_categories || [];
  const allLanguages = data.config?.default_languages || ["Telugu", "Hindi", "Tamil", "Kannada", "Malayalam", "English"];

  const wrap = h("section", { className: "card" });
  const unsavedEl = h("div", { className: "unsaved-banner", hidden: true },
    h("span", {}, "You have unsaved permission changes for this PIN."),
    h("strong", {}, "Click Save Changes below to apply."),
  );

  const markDirty = () => {
    ui.pinDirty = true;
    unsavedEl.hidden = false;
  };

  const langBox = h("div", { className: "check-grid" });
  function rebuildLanguageChecks() {
    const allowedLangs = new Set();
    for (const c of enabledCountries) {
      if (state.countries.has(c.name)) {
        (c.languages || []).forEach((l) => allowedLangs.add(l));
      }
    }
    const list = Array.from(allowedLangs);
    langBox.replaceChildren(
      ...(list.length === 0
        ? [h("span", { className: "muted" }, "Select at least one country above to choose its languages.")]
        : list.map((lang) => {
            const cb = h("input", {
              type: "checkbox",
              checked: state.languages.has(lang),
              onchange: () => {
                if (cb.checked) state.languages.add(lang); else state.languages.delete(lang);
                markDirty();
              },
            });
            return h("label", { className: "check-pill" }, cb, lang);
          })),
    );
  }

  const userNameIn = h("input", { value: state.user_name, required: true, oninput: () => { state.user_name = userNameIn.value; markDirty(); } });
  const noteIn = h("input", { value: state.note, oninput: () => { state.note = noteIn.value; markDirty(); } });
  const maxDevIn = h("input", { type: "number", min: 1, max: 50, value: state.max_devices, oninput: () => { state.max_devices = Number(maxDevIn.value) || 1; markDirty(); } });
  const expIn = h("input", { type: "date", value: state.expires_at, onchange: () => { state.expires_at = expIn.value; markDirty(); } });
  const enabledIn = h("input", { type: "checkbox", checked: state.enabled, onchange: () => { state.enabled = enabledIn.checked; markDirty(); } });

  const makeCheckList = (items, set, labelFn, valueFn, emptyText, onChangeExtra) => {
    if (!items.length) return h("div", { className: "muted" }, emptyText);
    return h("div", { className: "check-grid" }, items.map((item) => {
      const val = valueFn(item);
      const cb = h("input", {
        type: "checkbox",
        checked: set.has(val),
        onchange: () => {
          if (cb.checked) set.add(val); else set.delete(val);
          markDirty();
          if (onChangeExtra) onChangeExtra();
        },
      });
      return h("label", { className: "check-pill" }, cb, labelFn(item));
    }));
  };

  rebuildLanguageChecks();

  const pinDevices = data.devices.filter((d) => d.pin_id === pin.id);

  const form = h("form", {
    onsubmit: action(async () => {
      if (!state.user_name.trim()) throw new Error("User Name is required.");
      const totalAssigned =
        state.countries.size + state.playlists.size + state.live_repos.size + state.movie_repos.size;
      if (totalAssigned === 0) {
        const proceed = await new Promise((resolve) => {
          confirmDialog(
            "Save with zero content permissions?",
            "No countries, playlists, or repositories are assigned. This PIN will see an empty catalog until sources are granted.",
            "Save Anyway",
            async () => resolve(true),
          );
        });
        if (!proceed) return;
      }

      await run(db.from("vin_pins").update({
        user_name: state.user_name.trim(),
        note: state.note.trim(),
        enabled: state.enabled,
        max_devices: state.max_devices,
        expires_at: state.expires_at ? new Date(state.expires_at + "T23:59:59Z").toISOString() : null,
        strict_permissions: true,
        updated_at: new Date().toISOString(),
      }).eq("id", pin.id));

      // Replace grants atomically for this PIN
      await run(db.from("vin_pin_grants").delete().eq("pin_id", pin.id));
      const newGrants = [];
      const pushSet = (kind, set) => {
        let idx = 0;
        for (const value of set) newGrants.push({ pin_id: pin.id, kind, value, sort_order: idx++ });
      };
      pushSet("country", state.countries);
      pushSet("language", state.languages);
      pushSet("category", state.categories);
      pushSet("playlist", state.playlists);
      pushSet("live_repo", state.live_repos);
      pushSet("live_plugin", state.live_plugins);
      pushSet("movie_repo", state.movie_repos);
      pushSet("movie_plugin", state.movie_plugins);
      pushSet("movie_language", state.movie_languages);
      pushSet("movie_category", state.movie_categories);

      if (newGrants.length > 0) {
        await run(db.from("vin_pin_grants").insert(newGrants));
      }

      await audit("pin_permissions_update", "vin_pins", pin.id, null, {
        user_name: state.user_name.trim(),
        countries: Array.from(state.countries),
        live_repos: state.live_repos.size,
        playlists: state.playlists.size,
        movie_repos: state.movie_repos.size,
      });
      await bumpCatalog();
      ui.pinDirty = false;
      unsavedEl.hidden = true;
      await refreshAndRender("PIN & permissions saved.");
    }),
  },
    h("div", { className: "card-head" },
      h("div", {},
        h("h2", {}, `Edit PIN — ${pin.user_name || "Unnamed User"}`),
        h("p", { className: "muted" }, "Explicit permissions enforced server-side in vin_get_catalog."),
      ),
      h("div", { className: "actions" },
        h("button", { type: "button", className: "btn-sm", onclick: () => openResetPinModal(pin) }, "Reset / Regenerate PIN"),
        h("button", {
          type: "button",
          className: "btn-ghost",
          onclick: () => {
            if (ui.pinDirty) {
              confirmDialog("Discard unsaved changes?", "You have unsaved edits for this PIN.", "Discard", async () => {
                ui.pinDirty = false;
                ui.selectedPinId = null;
                render();
              });
            } else {
              ui.selectedPinId = null;
              render();
            }
          },
        }, "← Back to PINs"),
      ),
    ),
    unsavedEl,
    h("div", { className: "section-box" },
      h("h3", {}, "User Information"),
      h("div", { className: "row" }, field("User Name *", userNameIn), field("Admin Notes", noteIn)),
      h("div", { className: "row" }, field("Maximum Devices *", maxDevIn), field("Expiry Date", expIn)),
      h("label", { className: "check-pill" }, enabledIn, "PIN Enabled"),
    ),
    h("div", { className: "section-box" },
      h("h3", {}, "Country & Language Permissions"),
      h("div", { className: "muted" }, "Only globally enabled countries appear here. Languages dynamically filter to selected countries."),
      makeCheckList(enabledCountries, state.countries, (c) => c.name, (c) => c.name, "No countries enabled yet.", rebuildLanguageChecks),
      h("div", { className: "mt-sm" }, h("strong", {}, "Languages for Selected Countries"), langBox),
    ),
    h("div", { className: "section-box" },
      h("h3", {}, "Live TV Permissions (Independent of Movies)"),
      h("div", { className: "muted" }, "Live TV CloudStream Repositories"),
      makeCheckList(enabledLiveRepos, state.live_repos, (r) => `${r.name}${r.country ? ` (${r.country})` : ""}`, (r) => r.id, "No enabled Live TV CloudStream repos."),
      h("div", { className: "muted mt-sm" }, "Individual Live TV Plugins (optional restriction)"),
      makeCheckList(enabledLivePlugins, state.live_plugins, (p) => `${p.display_name || p.internal_name}`, (p) => p.internal_name, "No Live TV plugins synced yet (test/refresh a Live TV repo)."),
      h("div", { className: "muted mt-sm" }, "Live TV M3U Playlists"),
      makeCheckList(enabledPlaylists, state.playlists, (p) => `${p.name} [${p.country || "Global"} · ${p.language}]`, (p) => p.id, "No enabled M3U playlists."),
      h("div", { className: "muted mt-sm" }, "Live TV Categories"),
      makeCheckList(liveCategories, state.categories, (c) => c, (c) => c, "No Live TV categories configured."),
    ),
    h("div", { className: "section-box" },
      h("h3", {}, "Movies Permissions (Independent of Live TV)"),
      h("div", { className: "muted" }, "Movie CloudStream Repositories"),
      makeCheckList(enabledMovieRepos, state.movie_repos, (r) => `${r.name} (${r.language})`, (r) => r.id, "No enabled Movie CloudStream repos."),
      h("div", { className: "muted mt-sm" }, "Individual Movie Plugins (optional restriction)"),
      makeCheckList(enabledMoviePlugins, state.movie_plugins, (p) => `${p.display_name || p.internal_name}`, (p) => p.internal_name, "No Movie plugins synced yet (test/refresh a Movie repo)."),
      h("div", { className: "muted mt-sm" }, "Movie Languages"),
      makeCheckList(allLanguages, state.movie_languages, (l) => l, (l) => l, "No languages configured."),
      h("div", { className: "muted mt-sm" }, "Movie Categories"),
      makeCheckList(movieCategories, state.movie_categories, (c) => c, (c) => c, "No Movie categories configured."),
    ),
    h("div", { className: "section-box" },
      h("h3", {}, `Activated Devices (${pinDevices.filter((d) => d.active).length} active / ${pin.max_devices} max)`),
      pinDevices.length === 0
        ? h("div", { className: "muted" }, "No devices activated on this PIN yet.")
        : h("div", { className: "table-wrap" }, h("table", {},
            h("thead", {}, h("tr", {}, h("th", {}, "Device"), h("th", {}, "Status"), h("th", {}, "Last Login"), h("th", {}, "Action"))),
            h("tbody", {}, pinDevices.map((d) => h("tr", {},
              h("td", {}, d.device_name || d.device_id.slice(0, 12)),
              h("td", {}, d.active ? badge("Active", "ok") : badge("Revoked", "bad")),
              h("td", {}, fmtDateTime(d.last_login)),
              h("td", {}, h("div", { className: "actions" },
                h("button", {
                  type: "button",
                  className: "btn-sm",
                  onclick: action(async () => {
                    await run(db.from("vin_devices").update({ active: !d.active }).eq("pin_id", pin.id).eq("device_id", d.device_id));
                    await audit(d.active ? "device_revoke" : "device_restore", "vin_devices", d.device_id);
                    await refreshAndRender(d.active ? "Device revoked." : "Device re-enabled.");
                  }),
                }, d.active ? "Revoke" : "Re-enable"),
                h("button", {
                  type: "button",
                  className: "btn-sm btn-danger",
                  onclick: action(async () => {
                    await run(db.from("vin_devices").delete().eq("pin_id", pin.id).eq("device_id", d.device_id));
                    await audit("device_delete", "vin_devices", d.device_id);
                    await refreshAndRender("Device removed.");
                  }),
                }, "Remove"),
              )),
            ))),
          )),
    ),
    h("div", { className: "actions actions-end" },
      h("button", { type: "submit", className: "btn-primary" }, "Save Changes"),
    ),
  );

  wrap.append(form);
  return wrap;
}

/* ============================================================================
 * TABS 2 & 4 — CLOUDSTREAM MANAGER (Live TV vs Movies — strictly separate)
 * ============================================================================ */
function parseRepoPlugins(rawList, isLive) {
  const map = new Map();
  for (const entry of rawList || []) {
    const str = String(entry || "").trim();
    if (!str) continue;
    const idx = str.lastIndexOf("|");
    const name = idx >= 0 ? str.slice(0, idx).trim() : str;
    const tags = idx >= 0
      ? str.slice(idx + 1).split(",").map((s) => s.trim().toLowerCase()).filter(Boolean)
      : [isLive ? "live" : "movies"];
    if (!name) continue;
    const filtered = isLive ? tags.filter((t) => t === "live" || t === "sports") : ["movies"];
    if (filtered.length > 0) map.set(name, new Set(filtered));
  }
  return map;
}

function serializeRepoPlugins(selectedMap, isLive) {
  const out = [];
  for (const [name, set] of selectedMap.entries()) {
    if (!set || set.size === 0) continue;
    if (isLive) {
      const tags = ["live", "sports"].filter((t) => set.has(t));
      if (tags.length) out.push(`${name}|${tags.join(",")}`);
    } else if (set.has("movies")) {
      out.push(`${name}|movies`);
    }
  }
  return out;
}

function renderCloudstreamTab(repoType) {
  const isLive = repoType === "live";
  const title = isLive ? "Live TV – CloudStream" : "Movies – CloudStream";
  const repos = data.repos.filter((r) => (r.repo_type || "live") === repoType);
  const plugins = data.plugins.filter((p) => p.plugin_type === repoType);
  const editKey = isLive ? "editLiveRepoId" : "editMovieRepoId";
  const editingRepo = ui[editKey] ? repos.find((r) => r.id === ui[editKey]) : null;

  const nameIn = h("input", { value: editingRepo?.name || "", placeholder: isLive ? "e.g. India Live Repo" : "e.g. South Movies Repo", required: true });
  const urlIn = h("input", { type: "url", value: editingRepo?.url || "", placeholder: "https://…/repo.json", required: true });
  const countryIn = h("select", {},
    h("option", { value: "" }, "Global / Multi-Country"),
    ...data.countries.map((c) => h("option", { value: c.name, selected: (editingRepo?.country || "") === c.name }, c.name)),
  );
  const langIn = h("select", {},
    ...(data.config?.default_languages || ["English"]).map((l) => h("option", { value: l, selected: (editingRepo?.language || "English") === l }, l)),
  );
  const descIn = h("input", { value: editingRepo?.description || "", placeholder: "Optional description" });
  const enabledIn = h("input", { type: "checkbox", checked: editingRepo ? !!editingRepo.enabled : true });

  // Inline plugin selection state for this form
  const selectedMap = parseRepoPlugins(editingRepo?.plugins || [], isLive);
  let loadedPlugins = (editingRepo?.plugins || []).map((entry) => {
    const internalName = String(entry).split("|")[0].trim();
    const savedMeta = data.plugins.find((p) => p.repo_id === editingRepo?.id && p.internal_name === internalName);
    return {
      internalName,
      name: savedMeta?.display_name || internalName,
      tvTypes: [],
      language: savedMeta?.language || "",
    };
  }).filter((p) => p.internalName);
  let pluginFilter = "";
  let pluginsVerified = false;
  const verifyResults = new Map();

  const countBadge = h("span", { className: "badge" });
  const pluginListEl = h("div", { className: "plugin-list" });
  const filterIn = h("input", {
    type: "search",
    placeholder: "Filter by name, type or language…",
    oninput: () => { pluginFilter = filterIn.value.trim().toLowerCase(); renderPluginList(); },
  });

  function updateSummaryBadge() {
    if (isLive) {
      let liveCount = 0;
      let sportsCount = 0;
      for (const set of selectedMap.values()) {
        if (set.has("live")) liveCount++;
        if (set.has("sports")) sportsCount++;
      }
      countBadge.textContent = `${liveCount} Live TV · ${sportsCount} Sports`;
    } else {
      let movieCount = 0;
      for (const set of selectedMap.values()) {
        if (set.has("movies")) movieCount++;
      }
      countBadge.textContent = `${movieCount} Selected`;
    }
  }

  function renderPluginList() {
    updateSummaryBadge();
    if (!loadedPlugins.length) {
      pluginListEl.replaceChildren(
        h("div", { className: "muted mt-sm" }, "Paste a repository URL above and click Load Plugins to choose which plugins to install."),
      );
      return;
    }
    const visible = loadedPlugins.filter((p) => {
      if (!pluginFilter) return true;
      const hay = `${p.name} ${p.internalName} ${(p.tvTypes || []).join(" ")} ${p.language || ""}`.toLowerCase();
      return hay.includes(pluginFilter);
    });
    if (!visible.length) {
      pluginListEl.replaceChildren(h("div", { className: "muted mt-sm" }, "No plugins match your filter."));
      return;
    }

    pluginListEl.replaceChildren(...visible.map((p) => {
      const key = p.internalName;
      const curSet = selectedMap.get(key) || new Set();
      const subtitleParts = [];
      if (p.tvTypes && p.tvTypes.length) subtitleParts.push(p.tvTypes.join(", "));
      if (p.language) subtitleParts.push(p.language);

      const badges = [];
      if (p.status === 0) badges.push(badge("Down (status 0)", "bad"));
      else if (isLive && p.tvTypes && p.tvTypes.length && !p.tvTypes.some((t) => t.toLowerCase() === "live")) {
        badges.push(badge("Non-Live type", "warn"));
      }
      const vr = verifyResults.get(key.toLowerCase());
      if (vr) badges.push(badge(vr.ok ? "✓ .cs3 OK" : `✕ ${vr.reason}`, vr.ok ? "ok" : "bad"));

      let controls;
      if (isLive) {
        const makeSectionCheck = (tag, label) => {
          const cb = h("input", {
            type: "checkbox",
            checked: curSet.has(tag),
            onchange: () => {
              const s = selectedMap.get(key) || new Set();
              if (cb.checked) s.add(tag); else s.delete(tag);
              if (s.size) selectedMap.set(key, s); else selectedMap.delete(key);
              updateSummaryBadge();
            },
          });
          return h("label", { className: "check-pill" }, cb, label);
        };
        controls = h("div", { className: "actions" },
          makeSectionCheck("live", "Live TV"),
          makeSectionCheck("sports", "Sports"),
        );
      } else {
        const cb = h("input", {
          type: "checkbox",
          checked: curSet.has("movies"),
          onchange: () => {
            if (cb.checked) selectedMap.set(key, new Set(["movies"]));
            else selectedMap.delete(key);
            updateSummaryBadge();
          },
        });
        controls = h("label", { className: "check-pill" }, cb);
      }

      return h("div", { className: "plugin-row" },
        h("div", {},
          h("div", { className: "actions" }, h("strong", {}, p.name || p.internalName), ...badges),
          subtitleParts.length ? h("div", { className: "muted" }, subtitleParts.join(" · ")) : null,
        ),
        controls,
      );
    }));
  }

  renderPluginList();

  const loadBtn = h("button", {
    type: "button",
    className: "btn-primary",
    onclick: action(async () => {
      const u = urlIn.value.trim();
      if (!u) throw new Error("Enter a Repository URL first.");
      const res = await testUrlServerSide(u, "cloudstream");
      if (!res.ok) throw new Error(res.error || "Could not load plugins from repository.");
      loadedPlugins = res.plugins || [];
      verifyResults.clear();
      pluginsVerified = true;
      if (!nameIn.value.trim() && res.repoName) nameIn.value = res.repoName;
      renderPluginList();
      toast(`Loaded ${loadedPlugins.length} plugin(s). Tick the ones you want and click Verify Selected or Save.`);
    }),
  }, "Load Plugins");

  const verifySelectedBtn = h("button", {
    type: "button",
    className: "btn-sm btn-primary",
    onclick: action(async () => {
      const u = urlIn.value.trim();
      if (!u) throw new Error("Enter a Repository URL first.");
      const selectedNames = Array.from(selectedMap.keys());
      if (!selectedNames.length) throw new Error("Tick at least one plugin to verify.");
      const res = await testUrlServerSide(u, "verify-plugins", { plugins: selectedNames });
      verifyResults.clear();
      for (const r of res.results || []) {
        verifyResults.set(String(r.internalName || "").toLowerCase(), r);
      }
      renderPluginList();
      if (res.ok) toast(`All ${res.passed}/${res.total} selected plugin(s) verified (.cs3 reachable & active).`);
      else toast(`${res.passed || 0}/${res.total || selectedNames.length} plugins passed — see red badges for failures.`, "error");
    }),
  }, "Verify Selected (.cs3)");

  const untickBtn = h("button", {
    type: "button",
    className: "btn-sm",
    onclick: () => {
      selectedMap.clear();
      verifyResults.clear();
      renderPluginList();
    },
  }, "Untick All");

  const pluginPickerBox = h("div", { className: "plugin-picker" },
    h("div", { className: "actions actions-between" },
      h("div", {},
        h("strong", {}, "Select Plugins"),
        h("div", { className: "muted" }, isLive
          ? "Tick Live TV for country/India channels, or Sports for dedicated Browse → Sports plugins. Unticked plugins are not installed."
          : "Tick the movie plugins you want installed from this repository. Unticked plugins are not installed."),
      ),
      countBadge,
    ),
    h("div", { className: "toolbar mt-sm" }, filterIn, verifySelectedBtn, untickBtn),
    pluginListEl,
  );

  async function testRepoHealth(repo) {
    const selectedNames = Array.from(parseRepoPlugins(repo.plugins || [], isLive).keys());
    const now = new Date().toISOString();
    const res = selectedNames.length
      ? await testUrlServerSide(repo.url, "verify-plugins", { plugins: selectedNames })
      : await testUrlServerSide(repo.url, "cloudstream");

    if (!res.ok) {
      const failedList = (res.results || []).filter((r) => !r.ok);
      const errSummary = failedList.length
        ? `${failedList.length}/${res.total} selected plugins failed: ${failedList.map((f) => `${f.internalName} (${f.reason})`).join("; ")}`
        : String(res.error || "Validation failed");
      await run(db.from("vin_repos").update({
        last_tested_at: now,
        last_status: "error",
        last_error: errSummary.slice(0, 240),
        consecutive_failures: (repo.consecutive_failures || 0) + 1,
        updated_at: now,
      }).eq("id", repo.id));
      await refreshAndRender();
      if (res.results && res.results.length) {
        openModal(h("div", {},
          h("div", { className: "card-head" },
            h("div", {}, h("h2", {}, `Plugin Verification — ${repo.name}`), h("p", { className: "muted" }, `${res.passed}/${res.total} selected plugins are reachable and active.`)),
            h("button", { type: "button", className: "btn-ghost btn-sm", onclick: closeModal }, "Close"),
          ),
          h("div", { className: "table-wrap" }, h("table", {},
            h("thead", {}, h("tr", {}, h("th", {}, "Plugin"), h("th", {}, "Types"), h("th", {}, "Result"))),
            h("tbody", {}, res.results.map((r) => h("tr", {},
              h("td", {}, h("strong", {}, r.name || r.internalName), h("div", { className: "muted mono" }, r.internalName)),
              h("td", {}, (r.tvTypes || []).join(", ") || "—"),
              h("td", {}, badge(r.ok ? "✓ .cs3 OK" : r.reason, r.ok ? "ok" : "bad")),
            ))),
          )),
        ), true);
      } else {
        toast(`Test failed: ${res.error || "Unknown error"}`, "error");
      }
      return;
    }

    await run(db.from("vin_repos").update({
      last_tested_at: now,
      last_ok_at: now,
      last_status: "ok",
      last_error: "",
      consecutive_failures: 0,
      updated_at: now,
    }).eq("id", repo.id));
    await audit("repo_verify_ok", "vin_repos", repo.id, null, { passed: res.passed || res.pluginCount || 0 });
    await refreshAndRender(selectedNames.length
      ? `Verified ${res.passed}/${res.total} selected plugin(s) in ${repo.name} — all .cs3 packages reachable & active.`
      : `Repository healthy (${res.pluginCount || 0} plugins available). Click Edit / Select Plugins to choose plugins.`);
  }

  const repoForm = h("form", {
    className: "card",
    onsubmit: action(async () => {
      const now = new Date().toISOString();
      const serializedPlugins = serializeRepoPlugins(selectedMap, isLive);
      const payload = {
        name: nameIn.value.trim(),
        url: urlIn.value.trim(),
        country: isLive ? countryIn.value : "",
        language: langIn.value,
        description: descIn.value.trim(),
        enabled: enabledIn.checked,
        repo_type: repoType,
        plugins: serializedPlugins,
        updated_at: now,
      };
      if (pluginsVerified) {
        payload.last_tested_at = now;
        payload.last_ok_at = now;
        payload.last_status = "ok";
        payload.last_error = "";
        payload.consecutive_failures = 0;
      }

      let savedRepoId = editingRepo?.id;
      if (editingRepo) {
        await run(db.from("vin_repos").update(payload).eq("id", editingRepo.id));
        await audit("repo_update", "vin_repos", editingRepo.id, null, { name: payload.name, selected_plugins: serializedPlugins.length });
        ui[editKey] = null;
      } else {
        const inserted = await run(db.from("vin_repos").insert(payload).select("id").single());
        savedRepoId = inserted.id;
        await audit("repo_create", "vin_repos", savedRepoId, null, { name: payload.name, selected_plugins: serializedPlugins.length });
      }

      // Sync ONLY ticked plugins into vin_plugins so PIN assignment matches selected plugins
      if (savedRepoId) {
        await run(db.from("vin_plugins").delete().eq("repo_id", savedRepoId));
        const rows = [];
        for (const [internalName, set] of selectedMap.entries()) {
          if (!set || set.size === 0) continue;
          const meta = loadedPlugins.find((p) => p.internalName === internalName);
          rows.push({
            repo_id: savedRepoId,
            plugin_type: repoType,
            internal_name: internalName,
            display_name: meta?.name || internalName,
            country: isLive ? countryIn.value : "",
            language: meta?.language || langIn.value || "English",
            category: isLive ? (set.has("sports") && !set.has("live") ? "Sports" : "Live TV") : "Movies",
            enabled: true,
            assignable: true,
            last_refresh_status: "ok",
            last_refreshed_at: now,
            updated_at: now,
          });
        }
        if (rows.length > 0) {
          await run(db.from("vin_plugins").insert(rows));
        }
      }

      await bumpCatalog();
      await refreshAndRender(editingRepo
        ? `Repository updated (${serializedPlugins.length} plugin(s) selected).`
        : `Repository added (${serializedPlugins.length} plugin(s) selected).`);
    }),
  },
    h("div", { className: "card-head" },
      h("div", {},
        h("h2", {}, editingRepo ? `Edit ${title} Repo` : `Add ${title} Repository`),
        h("p", { className: "muted" }, isLive
          ? "Step 1: Paste the repo URL, click Load Plugins, and tick Live TV or Sports. Step 2: Assign plugins per PIN under PINs & Users."
          : "Step 1: Paste the repo URL, click Load Plugins, and tick the Movie plugins you want. Step 2: Assign them per PIN under PINs & Users."),
      ),
      editingRepo ? h("button", { type: "button", className: "btn-ghost btn-sm", onclick: () => { ui[editKey] = null; render(); } }, "Cancel Edit") : null,
    ),
    h("div", { className: "row" },
      field("Repository Name *", nameIn),
      isLive ? field("Country (Live TV, optional)", countryIn) : null,
      field("Default Language", langIn),
      field("Description", descIn),
    ),
    h("div", { className: "url-row" }, field("Repository URL (repo.json) *", urlIn), loadBtn),
    pluginPickerBox,
    h("div", { className: "actions actions-between" },
      h("label", { className: "check-pill" }, enabledIn, "Enabled globally"),
      h("button", { type: "submit", className: "btn-primary" }, editingRepo ? "Save Repository & Plugins" : "Add Repository & Plugins"),
    ),
  );

  const repoTable = h("section", { className: "card" },
    h("h2", {}, `${title} Repositories (${repos.length})`),
    h("div", { className: "table-wrap mt-sm" },
      h("table", {},
        h("thead", {}, h("tr", {},
          h("th", {}, "Name"),
          h("th", {}, isLive ? "Country / Lang" : "Language"),
          h("th", {}, "Selected Plugins"),
          h("th", {}, "Health"),
          h("th", {}, "Status"),
          h("th", {}, "Actions"),
        )),
        h("tbody", {},
          repos.length === 0
            ? h("tr", {}, h("td", { colSpan: 6, className: "muted" }, `No ${title} repositories added yet.`))
            : repos.map((r) => {
                const parsed = parseRepoPlugins(r.plugins || [], isLive);
                let pluginSummary;
                if (isLive) {
                  let lv = 0; let sp = 0;
                  for (const s of parsed.values()) { if (s.has("live")) lv++; if (s.has("sports")) sp++; }
                  pluginSummary = `${lv} Live TV · ${sp} Sports`;
                } else {
                  pluginSummary = `${parsed.size} plugin(s)`;
                }
                return h("tr", {},
                  h("td", {}, h("strong", {}, r.name), h("div", { className: "muted mono" }, r.url)),
                  h("td", {}, isLive ? `${r.country || "Global"} · ${r.language}` : r.language),
                  h("td", {}, pluginSummary),
                  h("td", {}, healthBadge(r.last_status, r.last_error), h("div", { className: "muted" }, fmtDateTime(r.last_tested_at))),
                  h("td", {}, r.enabled ? badge("Enabled", "ok") : badge("Disabled", "bad")),
                  h("td", {}, h("div", { className: "actions" },
                    h("button", { type: "button", className: "btn-sm btn-primary", onclick: () => { ui[editKey] = r.id; render(); } }, "Edit / Select Plugins"),
                    h("button", { type: "button", className: "btn-sm", onclick: action(() => testRepoHealth(r)) }, "Test Health"),
                    h("button", {
                      type: "button",
                      className: "btn-sm",
                      onclick: action(async () => {
                        await run(db.from("vin_repos").update({ enabled: !r.enabled, updated_at: new Date().toISOString() }).eq("id", r.id));
                        await audit("repo_toggle", "vin_repos", r.id, { enabled: r.enabled }, { enabled: !r.enabled });
                        await bumpCatalog();
                        await refreshAndRender(r.enabled ? "Repository disabled." : "Repository enabled.");
                      }),
                    }, r.enabled ? "Disable" : "Enable"),
                    h("button", {
                      type: "button",
                      className: "btn-sm btn-danger",
                      onclick: () => confirmDialog("Delete Repository?", `Delete "${r.name}" and its synced plugin records?`, "Delete", async () => {
                        await run(db.from("vin_repos").delete().eq("id", r.id));
                        await audit("repo_delete", "vin_repos", r.id, { name: r.name }, null);
                        await bumpCatalog();
                        await refreshAndRender("Repository deleted.");
                      }),
                    }, "Delete"),
                  )),
                );
              }),
        ),
      ),
    ),
  );

  const repoById = Object.fromEntries(repos.map((r) => [r.id, r]));
  const pluginTable = h("section", { className: "card" },
    h("h2", {}, `${isLive ? "Live TV" : "Movie"} Plugins (${plugins.length})`),
    h("p", { className: "muted" }, "Only enabled & assignable plugins appear in the PIN permission editor."),
    h("div", { className: "table-wrap mt-sm" },
      h("table", {},
        h("thead", {}, h("tr", {},
          h("th", {}, "Plugin"),
          h("th", {}, "Repository"),
          h("th", {}, "Country"),
          h("th", {}, "Language"),
          h("th", {}, "Category"),
          h("th", {}, "Status"),
          h("th", {}, "Actions"),
        )),
        h("tbody", {},
          plugins.length === 0
            ? h("tr", {}, h("td", { colSpan: 7, className: "muted" }, "Click 'Test & Refresh' on a repository above to populate plugins."))
            : plugins.map((p) => h("tr", {},
                h("td", {}, h("strong", {}, p.display_name || p.internal_name), h("div", { className: "muted mono" }, p.internal_name)),
                h("td", {}, repoById[p.repo_id]?.name || "—"),
                h("td", {}, p.country || "Global"),
                h("td", {}, p.language || "English"),
                h("td", {}, p.category || "—"),
                h("td", {}, p.enabled ? badge(p.assignable ? "Assignable" : "Enabled", "ok") : badge("Disabled", "bad")),
                h("td", {}, h("div", { className: "actions" },
                  h("button", {
                    type: "button",
                    className: "btn-sm",
                    onclick: action(async () => {
                      await run(db.from("vin_plugins").update({ enabled: !p.enabled, updated_at: new Date().toISOString() }).eq("id", p.id));
                      await audit("plugin_toggle", "vin_plugins", p.id, { enabled: p.enabled }, { enabled: !p.enabled });
                      await bumpCatalog();
                      await refreshAndRender("Plugin status updated.");
                    }),
                  }, p.enabled ? "Disable" : "Enable"),
                )),
              )),
        ),
      ),
    ),
  );

  const sections = [repoForm, repoTable, pluginTable];
  if (isLive) sections.push(renderCountriesAndConfigCard());
  else sections.push(renderMovieCategoriesCard());
  return sections;
}

function renderCountriesAndConfigCard() {
  const editC = ui.editCountryId ? data.countries.find((c) => c.id === ui.editCountryId) : null;
  const cName = h("input", { value: editC?.name || "", placeholder: "e.g. India", required: true });
  const cKw = h("input", { value: editC?.keywords || "", placeholder: "IN, IND, Telugu, Hindi…" });
  const cLangs = h("input", { value: (editC?.languages || []).join(", "), placeholder: "Telugu, Hindi, Tamil, English" });
  const cHasLang = h("input", { type: "checkbox", checked: editC ? !!editC.has_languages : false });
  const cEnabled = h("input", { type: "checkbox", checked: editC ? !!editC.enabled : true });

  return h("section", { className: "card" },
    h("div", { className: "card-head" },
      h("div", {},
        h("h2", {}, "Countries & Languages Configuration"),
        h("p", { className: "muted" }, "Controls which countries and per-country languages appear in the PIN editor and Android app."),
      ),
      editC ? h("button", { type: "button", className: "btn-ghost btn-sm", onclick: () => { ui.editCountryId = null; render(); } }, "Cancel Edit") : null,
    ),
    h("form", {
      onsubmit: action(async () => {
        const langs = cLangs.value.split(",").map((s) => s.trim()).filter(Boolean);
        const payload = {
          name: cName.value.trim(),
          keywords: cKw.value.trim(),
          languages: langs,
          has_languages: cHasLang.checked,
          enabled: cEnabled.checked,
          updated_at: new Date().toISOString(),
        };
        if (editC) {
          await run(db.from("vin_countries").update(payload).eq("id", editC.id));
          ui.editCountryId = null;
        } else {
          await run(db.from("vin_countries").insert(payload));
        }
        await audit("country_save", "vin_countries", payload.name, null, payload);
        await bumpCatalog();
        await refreshAndRender("Country configuration saved.");
      }),
    },
      h("div", { className: "row" }, field("Country Name *", cName), field("Languages (comma-separated)", cLangs), field("Channel Match Keywords", cKw)),
      h("div", { className: "actions actions-between mb-md" },
        h("div", { className: "actions" },
          h("label", { className: "check-pill" }, cHasLang, "Show language bar in app"),
          h("label", { className: "check-pill" }, cEnabled, "Enabled"),
        ),
        h("button", { type: "submit", className: "btn-primary" }, editC ? "Update Country" : "Add Country"),
      ),
    ),
    h("div", { className: "table-wrap" }, h("table", {},
      h("thead", {}, h("tr", {}, h("th", {}, "Country"), h("th", {}, "Languages"), h("th", {}, "Status"), h("th", {}, "Actions"))),
      h("tbody", {}, data.countries.map((c) => h("tr", {},
        h("td", {}, h("strong", {}, c.name)),
        h("td", {}, (c.languages || []).join(", ") || "—"),
        h("td", {}, c.enabled ? badge("Enabled", "ok") : badge("Disabled", "bad")),
        h("td", {}, h("div", { className: "actions" },
          h("button", { type: "button", className: "btn-sm", onclick: () => { ui.editCountryId = c.id; render(); } }, "Edit"),
          h("button", {
            type: "button",
            className: "btn-sm",
            onclick: action(async () => {
              await run(db.from("vin_countries").update({ enabled: !c.enabled, updated_at: new Date().toISOString() }).eq("id", c.id));
              await bumpCatalog();
              await refreshAndRender("Country updated.");
            }),
          }, c.enabled ? "Disable" : "Enable"),
        )),
      ))),
    )),
  );
}

function renderMovieCategoriesCard() {
  const catsIn = h("input", { value: (data.config?.movie_categories || []).join(", "), placeholder: "Telugu Movies, Hindi Movies, Tamil Movies…" });
  return h("form", {
    className: "card",
    onsubmit: action(async () => {
      const list = catsIn.value.split(",").map((s) => s.trim()).filter(Boolean);
      await run(db.from("vin_global_config").upsert({ id: 1, movie_categories: list, updated_at: new Date().toISOString() }));
      await audit("movie_categories_update", "vin_global_config", "1", null, { movie_categories: list });
      await bumpCatalog();
      await refreshAndRender("Movie categories saved.");
    }),
  },
    h("h2", {}, "Movie Categories (Global Configuration)"),
    h("p", { className: "muted" }, "Comma-separated categories available for Movie PIN assignments."),
    h("div", { className: "row mt-sm" }, field("Movie Categories", catsIn)),
    h("div", { className: "actions actions-end" },
      h("button", { type: "submit", className: "btn-primary" }, "Save Movie Categories"),
    ),
  );
}

/* ============================================================================
 * TAB 3 — LIVE TV M3U PLAYLISTS
 * ============================================================================ */
const M3U_STORAGE_BUCKET = "vin-m3u-playlists";
const M3U_MAX_BYTES = 10 * 1024 * 1024;

function extractM3uStoragePath(url) {
  const prefix = `${SUPABASE_URL}/storage/v1/object/public/${M3U_STORAGE_BUCKET}/`;
  if (typeof url === "string" && url.startsWith(prefix)) {
    return decodeURIComponent(url.slice(prefix.length));
  }
  return null;
}

function renderPlaylistsTab() {
  const editP = ui.editPlaylistId ? data.playlists.find((p) => p.id === ui.editPlaylistId) : null;
  const nameIn = h("input", { value: editP?.name || "", placeholder: "e.g. India Telugu HD", required: true });
  const urlIn = h("input", { type: "url", value: editP?.url || "", placeholder: "https://…/playlist.m3u8 (or upload a file below)", required: true });
  const countryIn = h("select", {},
    h("option", { value: "" }, "Global / Unassigned"),
    ...data.countries.map((c) => h("option", { value: c.name, selected: (editP?.country || "") === c.name }, c.name)),
  );
  const langIn = h("select", {},
    ...(data.config?.default_languages || ["English"]).map((l) => h("option", { value: l, selected: (editP?.language || "English") === l }, l)),
  );
  const catIn = h("input", { value: editP?.category || "Entertainment", placeholder: "e.g. Sports, News, Telugu", required: true });
  const descIn = h("input", { value: editP?.description || "", placeholder: "Optional description" });
  const enabledIn = h("input", { type: "checkbox", checked: editP ? !!editP.enabled : true });

  const uploadStatusEl = h("div", { className: "muted mt-xs" }, "Optional: upload a local .m3u or .m3u8 file to host it on Supabase Storage.");
  const fileIn = h("input", {
    type: "file",
    accept: ".m3u,.m3u8,audio/x-mpegurl,application/vnd.apple.mpegurl,text/plain",
  });
  fileIn.onchange = action(async () => {
    const file = fileIn.files?.[0];
    if (!file) return;
    if (file.size > M3U_MAX_BYTES) {
      toast("File is too large (max 10 MB).", "error");
      fileIn.value = "";
      return;
    }
    uploadStatusEl.textContent = `Validating "${file.name}"…`;
    const text = await file.text();
    const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
    const hasHeader = lines.some((l) => l.startsWith("#EXTM3U") || l.startsWith("#EXTINF"));
    const streamCount = lines.filter((l) => /^https?:\/\//i.test(l)).length;
    if (!hasHeader && streamCount === 0) {
      uploadStatusEl.textContent = "Invalid M3U file — no #EXTM3U header or stream URLs found.";
      toast("Selected file is not a valid M3U/M3U8 playlist.", "error");
      fileIn.value = "";
      return;
    }

    const ext = file.name.toLowerCase().endsWith(".m3u") ? "m3u" : "m3u8";
    const baseName = file.name.replace(/\.(m3u8?|txt)$/i, "");
    const safeSlug = baseName.replace(/[^a-z0-9_-]+/gi, "_").replace(/^_+|_+$/g, "").slice(0, 64) || "playlist";
    const storagePath = `playlists/${Date.now()}_${safeSlug}.${ext}`;

    uploadStatusEl.textContent = `Uploading "${file.name}" to Supabase Storage…`;
    const { error: upErr } = await db.storage
      .from(M3U_STORAGE_BUCKET)
      .upload(storagePath, file, {
        contentType: "application/vnd.apple.mpegurl",
        cacheControl: "300",
        upsert: false,
      });
    if (upErr) {
      const hint = /bucket/i.test(upErr.message || "")
        ? " Run supabase/migrations/011_vinodham_m3u_storage.sql in Supabase SQL Editor first."
        : "";
      uploadStatusEl.textContent = `Upload failed: ${upErr.message}.${hint}`;
      toast(`Upload failed: ${upErr.message}.${hint}`, "error");
      return;
    }

    const { data: pub } = db.storage.from(M3U_STORAGE_BUCKET).getPublicUrl(storagePath);
    if (!pub?.publicUrl) {
      uploadStatusEl.textContent = "Uploaded, but could not generate public URL.";
      toast("Could not generate public URL for uploaded M3U.", "error");
      return;
    }
    urlIn.value = pub.publicUrl;
    if (!nameIn.value.trim()) {
      nameIn.value = baseName.replace(/[_-]+/g, " ").trim();
    }
    uploadStatusEl.textContent = `Uploaded "${file.name}" (${streamCount} stream URL${streamCount === 1 ? "" : "s"} detected). Click ${editP ? "Update Playlist" : "Add Playlist"} to save.`;
    await audit("playlist_file_upload", "storage.objects", storagePath, null, { filename: file.name, streams: streamCount });
    toast(`Uploaded to Supabase Storage (${streamCount} streams). Click Save to attach it.`, "ok");
  });

  async function testPlaylist(pl) {
    const res = await testUrlServerSide(pl.url, "m3u");
    const now = new Date().toISOString();
    if (!res.ok) {
      await run(db.from("vin_playlists").update({
        last_tested_at: now,
        last_status: "error",
        last_error: String(res.error || "Invalid playlist").slice(0, 240),
        consecutive_failures: (pl.consecutive_failures || 0) + 1,
        updated_at: now,
      }).eq("id", pl.id));
      await refreshAndRender();
      toast(`Playlist test failed: ${res.error || "Invalid M3U"}`, "error");
      return;
    }
    await run(db.from("vin_playlists").update({
      last_tested_at: now,
      last_ok_at: now,
      last_refreshed_at: now,
      last_status: "ok",
      last_error: "",
      channel_count: res.channelCount || 0,
      consecutive_failures: 0,
      updated_at: now,
    }).eq("id", pl.id));
    await audit("playlist_test_ok", "vin_playlists", pl.id, null, { channel_count: res.channelCount || 0 });
    await refreshAndRender(`Playlist healthy — ${res.channelCount || 0} playable stream(s) found.`);
  }

  const form = h("form", {
    className: "card",
    onsubmit: action(async () => {
      const payload = {
        name: nameIn.value.trim(),
        url: urlIn.value.trim(),
        country: countryIn.value,
        language: langIn.value,
        category: catIn.value.trim(),
        description: descIn.value.trim(),
        enabled: enabledIn.checked,
        updated_at: new Date().toISOString(),
      };
      if (editP) {
        await run(db.from("vin_playlists").update(payload).eq("id", editP.id));
        await audit("playlist_update", "vin_playlists", editP.id, null, payload);
        ui.editPlaylistId = null;
      } else {
        await run(db.from("vin_playlists").insert(payload));
        await audit("playlist_create", "vin_playlists", payload.name, null, payload);
      }
      await bumpCatalog();
      await refreshAndRender(editP ? "Playlist updated." : "Playlist added. Click Test URL to validate M3U structure.");
    }),
  },
    h("div", { className: "card-head" },
      h("div", {},
        h("h2", {}, editP ? "Edit M3U Playlist" : "Add Live TV M3U / M3U8 Playlist"),
        h("p", { className: "muted" }, "Paste an M3U URL or upload an .m3u / .m3u8 file directly to Supabase Storage. Test URL validates M3U format server-side."),
      ),
      editP ? h("button", { type: "button", className: "btn-ghost btn-sm", onclick: () => { ui.editPlaylistId = null; render(); } }, "Cancel Edit") : null,
    ),
    h("div", { className: "row" }, field("Playlist Name *", nameIn), field("M3U / M3U8 URL *", urlIn)),
    h("div", { className: "row" },
      h("div", { className: "field" },
        h("label", {}, "Or Upload .m3u / .m3u8 File to Supabase"),
        fileIn,
        uploadStatusEl,
      ),
    ),
    h("div", { className: "row" }, field("Country", countryIn), field("Language", langIn), field("Category *", catIn)),
    h("div", { className: "row" }, field("Description", descIn)),
    h("div", { className: "actions actions-between" },
      h("label", { className: "check-pill" }, enabledIn, "Enabled globally"),
      h("button", { type: "submit", className: "btn-primary" }, editP ? "Update Playlist" : "Add Playlist"),
    ),
  );

  const list = h("section", { className: "card" },
    h("h2", {}, `M3U Playlists (${data.playlists.length})`),
    h("div", { className: "table-wrap mt-sm" },
      h("table", {},
        h("thead", {}, h("tr", {},
          h("th", {}, "Playlist"),
          h("th", {}, "Country / Lang / Cat"),
          h("th", {}, "Streams"),
          h("th", {}, "Health"),
          h("th", {}, "Status"),
          h("th", {}, "Actions"),
        )),
        h("tbody", {},
          data.playlists.length === 0
            ? h("tr", {}, h("td", { colSpan: 6, className: "muted" }, "No M3U playlists configured yet."))
            : data.playlists.map((p) => h("tr", {},
                h("td", {},
                  h("strong", {}, p.name),
                  extractM3uStoragePath(p.url) ? h("span", { className: "badge ok ml-sm" }, "Supabase File") : null,
                  p.description ? h("div", { className: "muted" }, p.description) : null,
                  h("div", { className: "muted mono" }, p.url),
                ),
                h("td", {}, `${p.country || "Global"} · ${p.language} · ${p.category}`),
                h("td", {}, p.channel_count ? String(p.channel_count) : "—"),
                h("td", {}, healthBadge(p.last_status, p.last_error), h("div", { className: "muted" }, fmtDateTime(p.last_tested_at))),
                h("td", {}, p.enabled ? badge("Enabled", "ok") : badge("Disabled", "bad")),
                h("td", {}, h("div", { className: "actions" },
                  h("button", { type: "button", className: "btn-sm btn-primary", onclick: action(() => testPlaylist(p)) }, "Test URL"),
                  h("button", { type: "button", className: "btn-sm", onclick: () => { ui.editPlaylistId = p.id; render(); } }, "Edit"),
                  h("button", {
                    type: "button",
                    className: "btn-sm",
                    onclick: action(async () => {
                      await run(db.from("vin_playlists").update({ enabled: !p.enabled, updated_at: new Date().toISOString() }).eq("id", p.id));
                      await bumpCatalog();
                      await refreshAndRender(p.enabled ? "Playlist disabled." : "Playlist enabled.");
                    }),
                  }, p.enabled ? "Disable" : "Enable"),
                  h("button", {
                    type: "button",
                    className: "btn-sm btn-danger",
                    onclick: () => confirmDialog("Delete Playlist?", `Delete "${p.name}"?`, "Delete", async () => {
                      await run(db.from("vin_playlists").delete().eq("id", p.id));
                      const storagePath = extractM3uStoragePath(p.url);
                      if (storagePath) {
                        await db.storage.from(M3U_STORAGE_BUCKET).remove([storagePath]).catch(() => {});
                      }
                      await audit("playlist_delete", "vin_playlists", p.id, { name: p.name }, null);
                      await bumpCatalog();
                      await refreshAndRender("Playlist deleted.");
                    }),
                  }, "Delete"),
                )),
              )),
        ),
      ),
    ),
  );

  return [form, list];
}

/* ============================================================================
 * TAB 5 — APP UPDATES (Independent 64-bit & 32-bit Android Configurations)
 * ============================================================================ */
function renderUpdatesTab() {
  const byAbi = Object.fromEntries((data.updates || []).map((u) => [u.abi, u]));

  function buildAbiCard(abi, title, subtitle) {
    const cur = byAbi[abi] || { version_code: 151, version_name: "1.0.3", download_url: "", notes: "", min_supported_version: 1, mandatory: false, enabled: true };
    const codeIn = h("input", { type: "number", min: 1, value: cur.version_code, required: true });
    const nameIn = h("input", { value: cur.version_name, required: true });
    const urlIn = h("input", { type: "url", value: cur.download_url, placeholder: `https://…/Vinodham-${abi === "arm64-v8a" ? "64bit" : "32bit"}.apk`, required: true });
    const minIn = h("input", { type: "number", min: 1, value: cur.min_supported_version || 1, required: true });
    const notesIn = h("textarea", { rows: 3, value: cur.notes || "", placeholder: "Release notes shown to users" });
    const mandatoryIn = h("input", { type: "checkbox", checked: !!cur.mandatory });
    const enabledIn = h("input", { type: "checkbox", checked: cur.enabled !== false });

    return h("form", {
      className: "card",
      onsubmit: action(async () => {
        const now = new Date().toISOString();
        const payload = {
          abi,
          version_code: Number(codeIn.value),
          version_name: nameIn.value.trim(),
          download_url: urlIn.value.trim(),
          min_supported_version: Number(minIn.value) || 1,
          mandatory: mandatoryIn.checked,
          enabled: enabledIn.checked,
          notes: notesIn.value.trim(),
          updated_at: now,
        };
        if (!payload.download_url.startsWith("https://")) {
          throw new Error("APK Download URL must use https://");
        }
        await run(db.from("vin_app_updates").upsert(payload, { onConflict: "abi" }));
        // Keep legacy vin_app_version row synced with arm64-v8a so older APKs keep working seamlessly.
        if (abi === "arm64-v8a") {
          await run(db.from("vin_app_version").upsert({
            id: 1,
            version_code: payload.version_code,
            version_name: payload.version_name,
            download_url: payload.download_url,
            notes: payload.notes,
            updated_at: now,
          }));
        }
        await audit("app_update_save", "vin_app_updates", abi, null, payload);
        await refreshAndRender(`Saved ${title} update configuration.`);
      }),
    },
      h("div", { className: "card-head" },
        h("div", {}, h("h2", {}, title), h("p", { className: "muted" }, subtitle)),
        badge(abi, cur.enabled !== false ? "ok" : "bad"),
      ),
      h("div", { className: "row" }, field("Version Code *", codeIn), field("Version Name *", nameIn), field("Min Supported Version", minIn)),
      h("div", { className: "row" }, field("HTTPS APK Download URL *", urlIn)),
      h("div", { className: "row" }, field("Release Notes", notesIn)),
      h("div", { className: "actions actions-between mt-sm" },
        h("div", { className: "actions" },
          h("label", { className: "check-pill" }, enabledIn, "Update Enabled"),
          h("label", { className: "check-pill" }, mandatoryIn, "Mandatory Update"),
        ),
        h("button", { type: "submit", className: "btn-primary" }, `Save ${abi}`),
      ),
      h("div", { className: "muted mt-sm" }, `Last updated: ${fmtDateTime(cur.updated_at)}`),
    );
  }

  return [
    h("div", { className: "grid-2" },
      buildAbiCard("arm64-v8a", "Android 64-bit (arm64-v8a)", "Phones, tablets, and 64-bit Android TV / Google TV devices."),
      buildAbiCard("armeabi-v7a", "Android 32-bit (armeabi-v7a)", "Amazon Fire TV Sticks, 32-bit Android TVs, and projectors (e.g. D2426)."),
    ),
  ];
}

/* ============================================================================
 * AUDIT & ERROR LOGS MODAL
 * ============================================================================ */
async function openLogsModal() {
  const [audits, errors] = await Promise.all([
    run(db.from("vin_audit_logs").select("*").order("created_at", { ascending: false }).limit(40)).catch(() => []),
    run(db.from("vin_error_logs").select("*").order("created_at", { ascending: false }).limit(40)).catch(() => []),
  ]);

  openModal(h("div", {},
    h("div", { className: "card-head" },
      h("div", {}, h("h2", {}, "Admin Audit Trail & Error Monitor"), h("p", { className: "muted" }, "Raw PINs and credentials are never logged.")),
      h("button", { type: "button", className: "btn-ghost btn-sm", onclick: closeModal }, "Close"),
    ),
    h("h3", {}, `Recent Admin Actions (${audits.length})`),
    h("div", { className: "table-wrap mb-md" }, h("table", {},
      h("thead", {}, h("tr", {}, h("th", {}, "Time"), h("th", {}, "Admin"), h("th", {}, "Action"), h("th", {}, "Resource"))),
      h("tbody", {}, audits.length === 0
        ? h("tr", {}, h("td", { colSpan: 4, className: "muted" }, "No audit logs recorded yet."))
        : audits.map((a) => h("tr", {},
            h("td", {}, fmtDateTime(a.created_at)),
            h("td", {}, a.admin_email || "admin"),
            h("td", {}, badge(a.action)),
            h("td", { className: "mono" }, `${a.resource_type}${a.resource_id ? ":" + a.resource_id.slice(0, 12) : ""}`),
          ))),
    )),
    h("h3", {}, `Recent System / Auth Errors (${errors.length})`),
    h("div", { className: "table-wrap" }, h("table", {},
      h("thead", {}, h("tr", {}, h("th", {}, "Time"), h("th", {}, "Category"), h("th", {}, "Message"))),
      h("tbody", {}, errors.length === 0
        ? h("tr", {}, h("td", { colSpan: 3, className: "muted" }, "No recent errors."))
        : errors.map((e) => h("tr", {},
            h("td", {}, fmtDateTime(e.created_at)),
            h("td", {}, badge(e.category, e.severity === "error" ? "bad" : "warn")),
            h("td", {}, e.message),
          ))),
    )),
  ), true);
}

/* ============================================================================
 * AUTH & SHELL
 * ============================================================================ */
function renderLogin() {
  tabsEl.replaceChildren();
  signoutBtn.hidden = true;
  logsBtn.hidden = true;
  adminEmailEl.hidden = true;

  const emailIn = h("input", { type: "email", required: true, autocomplete: "username", placeholder: "admin@example.com" });
  const passIn = h("input", { type: "password", required: true, autocomplete: "current-password" });

  main.replaceChildren(h("form", {
    className: "card login-card",
    onsubmit: action(async () => {
      const { data: authData, error } = await db.auth.signInWithPassword({
        email: emailIn.value.trim(),
        password: passIn.value,
      });
      if (error) throw new Error(error.message);
      if (authData?.user?.app_metadata?.role !== "admin") {
        await db.auth.signOut();
        throw new Error("This account does not have administrator privileges.");
      }
      session = authData.session;
      await reload();
      tab = "pins";
      render();
    }),
  },
    h("h2", {}, "Vinodham Admin Sign In"),
    h("p", { className: "muted" }, "Protected by Supabase Auth & server-side admin RLS."),
    h("div", { className: "row mt-md" }, field("Admin Email", emailIn)),
    h("div", { className: "row" }, field("Password", passIn)),
    h("button", { type: "submit", className: "btn-primary w-full" }, "Sign In"),
  ));
}

function render() {
  if (!session) { renderLogin(); return; }
  signoutBtn.hidden = false;
  logsBtn.hidden = false;
  adminEmailEl.textContent = session.user?.email || "";
  adminEmailEl.hidden = false;

  tabsEl.replaceChildren(...Object.entries(TABS).map(([key, label]) =>
    h("button", {
      type: "button",
      className: "tab" + (tab === key ? " active" : ""),
      onclick: () => {
        if (ui.pinDirty) {
          confirmDialog("Discard unsaved changes?", "Leave the PIN editor without saving?", "Discard", async () => {
            ui.pinDirty = false;
            ui.selectedPinId = null;
            tab = key;
            render();
          });
          return;
        }
        ui.selectedPinId = null;
        tab = key;
        render();
      },
    }, label),
  ));

  let content;
  if (tab === "pins") content = renderPinsTab();
  else if (tab === "live_cs") content = renderCloudstreamTab("live");
  else if (tab === "live_m3u") content = renderPlaylistsTab();
  else if (tab === "movies_cs") content = renderCloudstreamTab("movies");
  else if (tab === "updates") content = renderUpdatesTab();

  main.replaceChildren(...content);
}

signoutBtn.addEventListener("click", async () => {
  await db.auth.signOut();
  session = null;
  render();
});

logsBtn.addEventListener("click", () => { openLogsModal().catch((e) => toast(e.message, "error")); });

db.auth.onAuthStateChange((_event, nextSession) => {
  if (!nextSession) {
    session = null;
    render();
  }
});

(async () => {
  const { data: sessData } = await db.auth.getSession();
  if (sessData?.session && sessData.session.user?.app_metadata?.role === "admin") {
    session = sessData.session;
    try { await reload(); } catch (err) { toast(err.message || String(err), "error"); }
  }
  render();
})();
