const API = "https://graphql.anilist.co";
const LIST_KEY = "hikari-list";
const ORDER_KEY = "hikari-compile-order";
const MAX_VIDEO_BYTES = 500 * 1024 * 1024;

const GENRES = [
  "Action",
  "Adventure",
  "Comedy",
  "Drama",
  "Fantasy",
  "Mystery",
  "Romance",
  "Sci-Fi",
  "Slice of Life",
  "Sports",
  "Supernatural",
];

const MEDIA_FIELDS = `
  id
  title { romaji english native }
  coverImage { extraLarge large }
  bannerImage
  description
  averageScore
  episodes
  format
  status
  seasonYear
  genres
  duration
  studios(isMain: true) { nodes { name } }
  trailer { id site }
  externalLinks { site url type }
`;

const state = {
  view: "discover",
  genre: null,
  query: "",
  list: loadList(),
  uploads: [],
  cache: new Map(),
};

const heroEl = document.getElementById("hero");
const railsEl = document.getElementById("rails");
const genresEl = document.getElementById("genres");
const detail = document.getElementById("detail");
const detailBody = document.getElementById("detail-body");
const listCount = document.getElementById("list-count");
const searchForm = document.getElementById("search-form");
const searchInput = document.getElementById("q");

let searchTimer = 0;
let renderToken = 0;

function loadList() {
  try {
    const raw = JSON.parse(localStorage.getItem(LIST_KEY) || "[]");
    return Array.isArray(raw) ? raw : [];
  } catch {
    return [];
  }
}

function saveList() {
  localStorage.setItem(LIST_KEY, JSON.stringify(state.list));
  listCount.textContent = String(state.list.length);
}

function currentSeason(date = new Date()) {
  const month = date.getMonth();
  const year = date.getFullYear();
  if (month < 3) return { season: "WINTER", year };
  if (month < 6) return { season: "SPRING", year };
  if (month < 9) return { season: "SUMMER", year };
  return { season: "FALL", year };
}

function nextSeason(current) {
  const order = ["WINTER", "SPRING", "SUMMER", "FALL"];
  const index = order.indexOf(current.season);
  if (index === 3) return { season: "WINTER", year: current.year + 1 };
  return { season: order[index + 1], year: current.year };
}

async function anilist(query, variables) {
  const response = await fetch(API, {
    method: "POST",
    headers: { "content-type": "application/json", accept: "application/json" },
    body: JSON.stringify({ query, variables }),
  });
  if (response.status === 429) throw new Error("The catalog is busy. Try again in a moment.");
  const payload = await response.json();
  if (!response.ok || payload.errors) throw new Error("Could not load the catalog.");
  return payload.data;
}

function stripHtml(html) {
  if (!html) return "";
  const holder = document.createElement("div");
  holder.innerHTML = html.replace(/<br\s*\/?>/gi, "\n");
  return (holder.textContent || "").replace(/\n{3,}/g, "\n\n").trim();
}

function formatLabel(format) {
  return {
    TV: "TV",
    TV_SHORT: "Short",
    MOVIE: "Movie",
    SPECIAL: "Special",
    OVA: "OVA",
    ONA: "ONA",
    MUSIC: "Music",
  }[format] || "";
}

function statusLabel(status) {
  return {
    RELEASING: "Airing",
    FINISHED: "Finished",
    NOT_YET_RELEASED: "Upcoming",
    CANCELLED: "Cancelled",
    HIATUS: "Hiatus",
  }[status] || "";
}

function liveImage(media) {
  const upload = state.uploads.find((entry) => entry.id === media.id);
  return upload?.image || media.image || "";
}

function normalize(media) {
  if (typeof media.title === "string") {
    return {
      id: media.id,
      title: media.title,
      native: media.native || "",
      image: liveImage(media),
      banner: media.banner || "",
      score: media.score ?? null,
      type: media.type || "",
      episodes: media.episodes,
      synopsis: media.synopsis || "",
      genres: media.genres || [],
      status: typeof media.status === "string" ? media.status : "",
      year: media.year || "",
      duration: media.duration || "",
      studios: Array.isArray(media.studios) ? media.studios : [],
      trailer: media.trailer || null,
      streaming: media.streaming || [],
      uploaded: Boolean(media.uploaded),
      hasVideo: Boolean(media.hasVideo || media.videoUrl),
      videoUrl: media.videoUrl || "",
      duration: media.duration || 0,
    };
  }
  const title = media.title?.english || media.title?.romaji || "Untitled";
  const trailer = String(media.trailer?.site || "").toLowerCase() === "youtube" && media.trailer.id
    ? { url: `https://www.youtube.com/watch?v=${media.trailer.id}` }
    : null;
  return {
    id: media.id,
    title,
    native: media.title?.native || "",
    image: media.coverImage?.extraLarge || media.coverImage?.large || media.image || "",
    banner: media.bannerImage || "",
    score: media.averageScore ? media.averageScore / 10 : media.score || null,
    type: formatLabel(media.format) || media.type || "",
    episodes: media.episodes,
    synopsis: stripHtml(media.description) || media.synopsis || "",
    genres: (media.genres || []).map((name) => (typeof name === "string" ? { name } : name)),
    status: statusLabel(media.status) || media.status || "",
    year: media.seasonYear || media.year || "",
    duration: media.duration ? `${media.duration} min` : media.durationText || "",
    studios: media.studios?.nodes || media.studios || [],
    trailer,
    streaming: (media.externalLinks || [])
      .filter((link) => link.type === "STREAMING")
      .slice(0, 4)
      .map((link) => ({ name: link.site, url: link.url })),
    uploaded: false,
    hasVideo: false,
    videoUrl: "",
    duration: 0,
  };
}

function formatDuration(seconds) {
  if (!Number.isFinite(seconds) || seconds <= 0) return "";
  const total = Math.round(seconds);
  return `${Math.floor(total / 60)}:${String(total % 60).padStart(2, "0")}`;
}

function compact(anime) {
  return {
    id: anime.id,
    title: anime.title,
    image: anime.image || "",
    score: anime.score,
    type: anime.type,
    episodes: anime.episodes,
  };
}

function inList(id) {
  return state.list.some((item) => item.id === id);
}

function toggleList(anime, event) {
  event.stopPropagation();
  const item = compact(normalize(anime));
  if (inList(item.id)) state.list = state.list.filter((entry) => entry.id !== item.id);
  else state.list = [item, ...state.list];
  saveList();
  document.querySelectorAll(`[data-save="${item.id}"]`).forEach((button) => {
    const saved = inList(item.id);
    button.classList.toggle("is-on", saved);
    button.textContent = saved ? "♥" : "♡";
    button.setAttribute("aria-pressed", String(saved));
  });
  const heroSave = document.getElementById("hero-save");
  if (heroSave && heroEl.dataset.feature === String(item.id)) {
    heroSave.textContent = inList(item.id) ? "Saved" : "Save";
  }
  if (state.view === "list") render();
}

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (char) => ({
    "&": "&amp;",
    "<": "&lt;",
    ">": "&gt;",
    '"': "&quot;",
    "'": "&#39;",
  }[char]));
}

function card(anime) {
  const item = normalize(anime);
  const button = document.createElement("button");
  button.type = "button";
  button.className = "card";
  button.innerHTML = `
    <div class="poster">
      <img alt="" loading="lazy">
      <button type="button" class="save" data-save="${item.id}" aria-label="Save ${escapeHtml(item.title)}">♡</button>
      ${item.score ? `<span class="card-score">${Number(item.score).toFixed(1)}</span>` : ""}
    </div>
    <p class="card-title"></p>
    <p class="card-meta"></p>
  `;
  const image = button.querySelector("img");
  image.src = item.image;
  image.alt = item.title;
  button.querySelector(".card-title").textContent = item.title;
  button.querySelector(".card-meta").textContent = [
    item.uploaded ? "Yours" : "",
    item.hasVideo ? "Video" : "",
    formatDuration(item.duration),
    item.type,
    item.episodes ? `${item.episodes} eps` : "",
  ].filter(Boolean).join(" · ");
  const save = button.querySelector(".save");
  const saved = inList(item.id);
  save.classList.toggle("is-on", saved);
  save.textContent = saved ? "♥" : "♡";
  save.setAttribute("aria-pressed", String(saved));
  save.addEventListener("click", (event) => toggleList(item, event));
  button.addEventListener("click", () => openDetail(item.id));
  return button;
}

function renderGenres() {
  genresEl.innerHTML = "";
  const all = document.createElement("button");
  all.type = "button";
  all.className = "genre" + (state.genre ? "" : " is-active");
  all.textContent = "All";
  all.addEventListener("click", () => {
    state.genre = null;
    state.query = "";
    searchInput.value = "";
    state.view = "discover";
    setActiveNav("discover");
    render();
  });
  genresEl.append(all);
  GENRES.forEach((name) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "genre" + (state.genre === name ? " is-active" : "");
    button.textContent = name;
    button.addEventListener("click", () => {
      state.genre = name;
      state.query = "";
      searchInput.value = "";
      state.view = "genre";
      setActiveNav("");
      render();
    });
    genresEl.append(button);
  });
}

function setActiveNav(view) {
  document.querySelectorAll(".nav-btn").forEach((button) => {
    button.classList.toggle("is-active", button.dataset.nav === view);
  });
}

function rail(title, index, items) {
  const section = document.createElement("section");
  section.className = "rail";
  section.innerHTML = `<div class="rail-head"><h2><span class="index">${index}</span>${escapeHtml(title)}</h2></div>`;
  const row = document.createElement("div");
  row.className = "row";
  items.forEach((anime) => row.append(card(anime)));
  section.append(row);
  return section;
}

function showStatus(message) {
  heroEl.hidden = state.view !== "discover";
  railsEl.innerHTML = `<p class="status">${escapeHtml(message)}</p>`;
}

function renderHero(anime) {
  const item = normalize(anime);
  heroEl.hidden = false;
  heroEl.setAttribute("aria-busy", "false");
  heroEl.style.backgroundImage = item.banner ? `url("${item.banner}")` : "";
  heroEl.innerHTML = `
    <div class="hero-copy">
      <p class="kicker">Now airing</p>
      <h1></h1>
      <div class="meta-row"></div>
      <p class="lede"></p>
      <div class="hero-actions">
        <button type="button" class="btn" id="hero-open">Open details</button>
        <button type="button" class="btn ghost" id="hero-save">Save</button>
      </div>
    </div>
    <div class="hero-poster">
      <img alt="">
      ${item.score ? `<span class="score-badge">${Number(item.score).toFixed(1)}</span>` : ""}
    </div>
  `;
  heroEl.querySelector("h1").textContent = item.title;
  heroEl.querySelector(".lede").textContent = (item.synopsis || "No synopsis yet.").slice(0, 220);
  const meta = heroEl.querySelector(".meta-row");
  [item.type, item.episodes ? `${item.episodes} episodes` : item.status, ...item.genres.slice(0, 3).map((genre) => genre.name)]
    .filter(Boolean)
    .forEach((label) => {
      const pill = document.createElement("span");
      pill.className = "pill";
      pill.textContent = label;
      meta.append(pill);
    });
  const image = heroEl.querySelector("img");
  image.src = item.image;
  image.alt = `${item.title} poster`;
  heroEl.dataset.feature = String(item.id);
  heroEl.querySelector("#hero-open").addEventListener("click", () => openDetail(item.id));
  const save = heroEl.querySelector("#hero-save");
  const sync = () => { save.textContent = inList(item.id) ? "Saved" : "Save"; };
  sync();
  save.addEventListener("click", (event) => {
    toggleList(item, event);
    sync();
  });
}

async function loadHome(token) {
  heroEl.hidden = false;
  genresEl.hidden = false;
  railsEl.innerHTML = `<p class="status">Gathering this season…</p>`;
  const season = currentSeason();
  const upcoming = nextSeason(season);
  const query = `
    query ($nextSeason: MediaSeason, $nextYear: Int) {
      airing: Page(page: 1, perPage: 18) {
        media(type: ANIME, status: RELEASING, isAdult: false, sort: TRENDING_DESC) { ${MEDIA_FIELDS} }
      }
      top: Page(page: 1, perPage: 18) {
        media(type: ANIME, isAdult: false, sort: POPULARITY_DESC) { ${MEDIA_FIELDS} }
      }
      upcoming: Page(page: 1, perPage: 12) {
        media(type: ANIME, season: $nextSeason, seasonYear: $nextYear, status: NOT_YET_RELEASED, isAdult: false, sort: POPULARITY_DESC) { ${MEDIA_FIELDS} }
      }
    }
  `;
  const data = await anilist(query, {
    nextSeason: upcoming.season,
    nextYear: upcoming.year,
  });
  if (token !== renderToken) return;
  const now = data.airing.media || [];
  if (now[0]) renderHero(now[0]);
  railsEl.innerHTML = "";
  if (state.uploads.length) railsEl.append(rail("Your uploads", "00", state.uploads));
  if (now.length) railsEl.append(rail("Airing now", "01", now));
  if (data.top.media?.length) railsEl.append(rail("Most watched", "02", data.top.media));
  if (data.upcoming.media?.length) railsEl.append(rail("Coming up", "03", data.upcoming.media));
}

async function loadCollection(mediaArgs, variables, title, token) {
  heroEl.hidden = true;
  heroEl.style.backgroundImage = "";
  genresEl.hidden = false;
  railsEl.innerHTML = `<p class="status">Loading ${escapeHtml(title)}…</p>`;
  const defs = Object.keys(variables).map((key) => {
    const type = key === "year" ? "Int" : key === "season" ? "MediaSeason" : "String";
    return `$${key}: ${type}`;
  });
  const header = defs.length ? `query (${defs.join(", ")})` : "query";
  const filters = mediaArgs ? `, ${mediaArgs}` : "";
  const data = await anilist(`
    ${header} {
      Page(page: 1, perPage: 24) {
        media(type: ANIME, isAdult: false, sort: POPULARITY_DESC${filters}) { ${MEDIA_FIELDS} }
      }
    }
  `, variables);
  if (token !== renderToken) return;
  const items = data.Page.media || [];
  railsEl.innerHTML = "";
  const section = document.createElement("section");
  section.className = "rail";
  section.innerHTML = `<div class="rail-head"><h2>${escapeHtml(title)}</h2></div>`;
  const grid = document.createElement("div");
  grid.className = "grid";
  const local = localUploads();
  const merged = [...local, ...items.filter((anime) => !local.some((entry) => entry.id === anime.id))];
  if (!merged.length) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "Nothing matched.";
    grid.append(empty);
  } else {
    merged.forEach((anime) => grid.append(card(anime)));
  }
  section.append(grid);
  railsEl.append(section);
}

function localUploads() {
  if (state.query) {
    const query = state.query.toLowerCase();
    return state.uploads.filter((item) => item.title.toLowerCase().includes(query));
  }
  if (state.view === "genre" && state.genre) {
    return state.uploads.filter((item) => item.genres.some((genre) => genre.name === state.genre));
  }
  return [];
}

function renderUploads() {
  heroEl.hidden = true;
  heroEl.style.backgroundImage = "";
  genresEl.hidden = true;
  railsEl.innerHTML = "";
  const section = document.createElement("section");
  section.className = "rail";
  const head = document.createElement("div");
  head.className = "rail-head";
  head.innerHTML = `<h2>Your uploads</h2>`;
  const add = document.createElement("button");
  add.type = "button";
  add.className = "btn";
  add.textContent = "Upload";
  add.addEventListener("click", openUpload);
  head.append(add);
  section.append(head);
  const grid = document.createElement("div");
  grid.className = "grid";
  if (!state.uploads.length) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "Upload a poster or a video and it shows up here.";
    grid.append(empty);
  } else {
    state.uploads.forEach((anime) => grid.append(card(anime)));
  }
  section.append(grid);
  railsEl.append(section);
}

function loadOrder() {
  try {
    const raw = JSON.parse(localStorage.getItem(ORDER_KEY) || "[]");
    return Array.isArray(raw) ? raw : [];
  } catch {
    return [];
  }
}

function saveOrder(ids) {
  localStorage.setItem(ORDER_KEY, JSON.stringify(ids));
}

function compileList() {
  const videos = state.uploads.filter((item) => item.hasVideo);
  const ranked = [];
  loadOrder().forEach((id) => {
    const found = videos.find((item) => item.id === id);
    if (found) ranked.push(found);
  });
  videos.forEach((item) => {
    if (!ranked.some((entry) => entry.id === item.id)) ranked.push(item);
  });
  return ranked;
}

function renderCompiler() {
  heroEl.hidden = true;
  heroEl.style.backgroundImage = "";
  genresEl.hidden = true;
  railsEl.innerHTML = "";
  const section = document.createElement("section");
  section.className = "rail compiler";
  const head = document.createElement("div");
  head.className = "rail-head";
  head.innerHTML = `<h2>Compiler</h2>`;
  const add = document.createElement("button");
  add.type = "button";
  add.className = "btn";
  add.textContent = "Add a video";
  add.addEventListener("click", openUpload);
  head.append(add);
  section.append(head);
  const clips = compileList();
  const player = document.createElement("video");
  player.className = "compiler-player";
  player.controls = true;
  player.playsInline = true;
  player.setAttribute("aria-label", "Compilation player");
  section.append(player);
  if (!clips.length) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "Upload a video and it becomes the next clip in your compilation.";
    section.append(empty);
    railsEl.append(section);
    return;
  }
  const play = document.createElement("button");
  play.type = "button";
  play.className = "btn";
  play.textContent = "Play compilation";
  section.append(play);
  const list = document.createElement("ol");
  list.className = "compile-list";
  let compileIndex = 0;
  const mark = () => {
    list.querySelectorAll(".compile-item").forEach((row, index) => {
      row.classList.toggle("is-playing", index === compileIndex);
    });
  };
  const playAt = async (index) => {
    if (!clips[index]) return;
    compileIndex = index;
    mark();
    play.textContent = "Loading…";
    play.disabled = true;
    try {
      const url = clips[index].videoUrl || await videoUrlFor(clips[index].id);
      clips[index].videoUrl = url;
      if (!url) throw new Error("That clip has no video.");
      player.src = url;
      player.poster = clips[index].image || "";
      await player.play();
    } catch (error) {
      play.textContent = error.message || "Could not play that clip.";
      return;
    } finally {
      play.disabled = false;
      if (play.textContent === "Loading…") play.textContent = "Play compilation";
    }
  };
  player.addEventListener("ended", () => {
    if (compileIndex + 1 < clips.length) playAt(compileIndex + 1);
  });
  play.addEventListener("click", () => playAt(0));
  clips.forEach((clip, index) => {
    const row = document.createElement("li");
    row.className = "compile-item";
    const number = document.createElement("span");
    number.textContent = String(index + 1).padStart(2, "0");
    const name = document.createElement("button");
    name.type = "button";
    name.className = "btn ghost";
    name.textContent = [clip.title, formatDuration(clip.duration)].filter(Boolean).join(" · ");
    name.addEventListener("click", () => playAt(index));
    const actions = document.createElement("div");
    actions.className = "compile-actions";
    const up = document.createElement("button");
    up.type = "button";
    up.className = "btn ghost";
    up.textContent = "Up";
    up.disabled = index === 0;
    up.addEventListener("click", () => moveClip(clip.id, -1));
    const down = document.createElement("button");
    down.type = "button";
    down.className = "btn ghost";
    down.textContent = "Down";
    down.disabled = index === clips.length - 1;
    down.addEventListener("click", () => moveClip(clip.id, 1));
    actions.append(up, down);
    row.append(number, name, actions);
    list.append(row);
  });
  section.append(list);
  railsEl.append(section);
}

function moveClip(id, delta) {
  const ids = compileList().map((clip) => clip.id);
  const index = ids.indexOf(id);
  const next = index + delta;
  if (index < 0 || next < 0 || next >= ids.length) return;
  [ids[index], ids[next]] = [ids[next], ids[index]];
  saveOrder(ids);
  render();
}

function renderList() {
  heroEl.hidden = true;
  heroEl.style.backgroundImage = "";
  genresEl.hidden = true;
  railsEl.innerHTML = "";
  const section = document.createElement("section");
  section.className = "rail";
  section.innerHTML = `<div class="rail-head"><h2>My list</h2></div>`;
  const grid = document.createElement("div");
  grid.className = "grid";
  if (!state.list.length) {
    const empty = document.createElement("p");
    empty.className = "empty";
    empty.textContent = "Save a title and it stays on this device.";
    grid.append(empty);
  } else {
    state.list.forEach((anime) => grid.append(card(anime)));
  }
  section.append(grid);
  railsEl.append(section);
}

async function render() {
  const token = ++renderToken;
  renderGenres();
  try {
    if (state.query) {
      await loadCollection("search: $search", { search: state.query }, `Results for “${state.query}”`, token);
      return;
    }
    if (state.view === "genre" && state.genre) {
      await loadCollection("genre: $genre", { genre: state.genre }, state.genre, token);
      return;
    }
    if (state.view === "season") {
      const season = currentSeason();
      const label = `${season.season[0]}${season.season.slice(1).toLowerCase()} ${season.year}`;
      await loadCollection("season: $season, seasonYear: $year", { season: season.season, year: season.year }, label, token);
      return;
    }
    if (state.view === "top") {
      await loadCollection("", {}, "Most watched", token);
      return;
    }
    if (state.view === "uploads") {
      renderUploads();
      return;
    }
    if (state.view === "compiler") {
      renderCompiler();
      return;
    }
    if (state.view === "list") {
      renderList();
      return;
    }
    await loadHome(token);
  } catch (error) {
    if (token !== renderToken) return;
    showStatus(error.message || "Something went wrong.");
    if (!state.query && state.view === "discover" && state.uploads.length) {
      railsEl.append(rail("Your uploads", "00", state.uploads));
    }
  }
}

function fillDetail(item) {
  detailBody.innerHTML = `
    <div class="close-row"><button type="button" id="close-detail">Close</button></div>
    ${item.videoUrl ? `<video class="player" controls playsinline src="${escapeHtml(item.videoUrl)}"></video>` : ""}
    <div class="detail-hero">
      <img alt="">
      <div>
        <h2></h2>
        <p class="jp"></p>
        <div class="meta-row" id="detail-meta"></div>
        <p class="synopsis"></p>
        <div class="links" id="detail-links"></div>
      </div>
    </div>
  `;
  detailBody.querySelector("#close-detail").addEventListener("click", () => detail.close());
  const image = detailBody.querySelector("img");
  image.src = item.image;
  image.alt = `${item.title} poster`;
  detailBody.querySelector("h2").textContent = item.title;
  detailBody.querySelector(".jp").textContent = item.native || "";
  detailBody.querySelector(".synopsis").textContent = item.synopsis || "No synopsis yet.";
  const meta = detailBody.querySelector("#detail-meta");
  const studio = item.studios?.[0]?.name;
  [
    item.score ? `Score ${Number(item.score).toFixed(1)}` : "",
    item.type,
    item.episodes ? `${item.episodes} eps` : "",
    item.duration,
    item.status,
    item.year,
    studio,
  ].filter(Boolean).forEach((label) => {
    const pill = document.createElement("span");
    pill.className = "pill";
    pill.textContent = label;
    meta.append(pill);
  });
  item.genres.forEach((genre) => {
    const pill = document.createElement("span");
    pill.className = "pill";
    pill.textContent = genre.name;
    meta.append(pill);
  });
  const links = detailBody.querySelector("#detail-links");
  if (item.trailer?.url) {
    const trailer = document.createElement("a");
    trailer.href = item.trailer.url;
    trailer.target = "_blank";
    trailer.rel = "noreferrer";
    trailer.textContent = "Trailer";
    links.append(trailer);
  }
  item.streaming.forEach((stream) => {
    const link = document.createElement("a");
    link.href = stream.url;
    link.target = "_blank";
    link.rel = "noreferrer";
    link.textContent = stream.name;
    links.append(link);
  });
  const save = document.createElement("button");
  save.type = "button";
  save.className = "btn";
  save.textContent = inList(item.id) ? "Saved" : "Save to my list";
  save.addEventListener("click", (event) => {
    toggleList(item, event);
    save.textContent = inList(item.id) ? "Saved" : "Save to my list";
  });
  links.append(save);
  if (item.uploaded) {
    const remove = document.createElement("button");
    remove.type = "button";
    remove.className = "btn danger";
    remove.textContent = "Remove upload";
    remove.addEventListener("click", () => removeUpload(item.id));
    links.append(remove);
  }
}

async function openDetail(id) {
  detail.showModal();
  detailBody.innerHTML = `<div class="close-row"><button type="button" id="close-detail">Close</button></div><p class="status">Opening…</p>`;
  detailBody.querySelector("#close-detail").addEventListener("click", () => detail.close());
  try {
    const upload = state.uploads.find((entry) => entry.id === id);
    if (upload) {
      const item = normalize(upload);
      if (upload.hasVideo) item.videoUrl = upload.videoUrl || await videoUrlFor(upload.id);
      fillDetail(item);
      return;
    }
    let item = state.cache.get(id);
    if (!item) {
      const data = await anilist(`query ($id: Int) { Media(id: $id, type: ANIME) { ${MEDIA_FIELDS} } }`, { id });
      item = normalize(data.Media);
      state.cache.set(id, item);
    }
    fillDetail(item);
  } catch (error) {
    detailBody.innerHTML = `<div class="close-row"><button type="button" id="close-detail">Close</button></div><p class="status">${escapeHtml(error.message || "Could not open this title.")}</p>`;
    detailBody.querySelector("#close-detail").addEventListener("click", () => detail.close());
  }
}

document.querySelectorAll(".nav-btn, .brand").forEach((button) => {
  button.addEventListener("click", (event) => {
    event.preventDefault();
    state.view = button.dataset.nav;
    state.genre = null;
    state.query = "";
    searchInput.value = "";
    setActiveNav(state.view);
    render();
  });
});

searchForm.addEventListener("submit", (event) => {
  event.preventDefault();
  state.query = searchInput.value.trim();
  state.genre = null;
  state.view = state.query ? "search" : "discover";
  setActiveNav(state.query ? "" : "discover");
  render();
});

searchInput.addEventListener("input", () => {
  window.clearTimeout(searchTimer);
  searchTimer = window.setTimeout(() => {
    state.query = searchInput.value.trim();
    state.genre = null;
    state.view = state.query ? "search" : "discover";
    setActiveNav(state.query ? "" : "discover");
    render();
  }, 450);
});

detail.addEventListener("click", (event) => {
  if (event.target === detail) detail.close();
});
detail.addEventListener("close", () => {
  detailBody.querySelectorAll("video").forEach((video) => video.pause());
});

document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && detail.open) detail.close();
});

const uploadDialog = document.getElementById("upload");
const uploadForm = document.getElementById("upload-form");
const posterInput = document.getElementById("poster");
const videoInput = document.getElementById("video");
const posterPreview = document.getElementById("poster-preview");
const dropLabel = document.getElementById("drop-label");
const videoLabel = document.getElementById("video-label");
const uploadError = document.getElementById("upload-error");
const uploadSubmit = document.getElementById("upload-submit");

function openDb() {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open("hikari", 2);
    request.onupgradeneeded = () => {
      const db = request.result;
      if (!db.objectStoreNames.contains("uploads")) db.createObjectStore("uploads", { keyPath: "id" });
      if (!db.objectStoreNames.contains("videos")) db.createObjectStore("videos", { keyPath: "id" });
    };
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
    request.onblocked = () => reject(new Error("Close other Hikari tabs and try again."));
  });
}

function rememberUpload(record) {
  if (record.image && String(record.image).startsWith("blob:")) URL.revokeObjectURL(record.image);
  const image = record.imageBlob ? URL.createObjectURL(record.imageBlob) : "";
  return {
    id: record.id,
    title: record.title,
    image,
    type: record.type,
    episodes: record.episodes,
    synopsis: record.synopsis,
    genres: record.genres || [],
    status: "Uploaded",
    year: record.year,
    uploaded: true,
    hasVideo: Boolean(record.hasVideo),
    duration: record.duration || 0,
    videoUrl: "",
  };
}

async function videoUrlFor(id) {
  const cached = state.uploads.find((entry) => entry.id === id);
  if (cached?.videoUrl) return cached.videoUrl;
  const db = await openDb();
  const record = await new Promise((resolve, reject) => {
    const request = db.transaction("videos", "readonly").objectStore("videos").get(id);
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(request.error);
  });
  db.close();
  if (!record?.videoBlob) return "";
  const url = URL.createObjectURL(record.videoBlob);
  if (cached) cached.videoUrl = url;
  return url;
}

async function readUploads() {
  const db = await openDb();
  const records = await new Promise((resolve, reject) => {
    const request = db.transaction("uploads", "readonly").objectStore("uploads").getAll();
    request.onsuccess = () => resolve(request.result || []);
    request.onerror = () => reject(request.error);
  });
  db.close();
  return records
    .sort((a, b) => b.created - a.created)
    .map(rememberUpload);
}

function openUpload() {
  uploadError.hidden = true;
  uploadDialog.showModal();
}

function showUploadError(message) {
  uploadError.hidden = false;
  uploadError.textContent = message;
}

function isVideoFile(file) {
  if (file.type.startsWith("video/")) return true;
  return /\.(mp4|webm|ogg|ogv|mov|m4v)$/i.test(file.name);
}

function readVideo(file) {
  return new Promise((resolve, reject) => {
    const source = URL.createObjectURL(file);
    const video = document.createElement("video");
    video.muted = true;
    video.playsInline = true;
    video.preload = "auto";
    let settled = false;
    const fail = () => {
      if (settled) return;
      settled = true;
      URL.revokeObjectURL(source);
      reject(new Error("Could not read that video. Use MP4 or WebM."));
    };
    const finish = () => {
      if (settled) return;
      settled = true;
      const width = video.videoWidth || 320;
      const height = video.videoHeight || 180;
      const scale = Math.min(1, 900 / Math.max(width, height));
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(width * scale));
      canvas.height = Math.max(1, Math.round(height * scale));
      canvas.getContext("2d").drawImage(video, 0, 0, canvas.width, canvas.height);
      const duration = Number.isFinite(video.duration) ? video.duration : 0;
      canvas.toBlob((blob) => {
        URL.revokeObjectURL(source);
        if (!blob) reject(new Error("Could not make a poster from that video."));
        else resolve({ poster: blob, duration });
      }, "image/jpeg", 0.82);
    };
    video.onerror = fail;
    video.onloadeddata = () => {
      const duration = video.duration;
      if (Number.isFinite(duration) && duration > 0.3) video.currentTime = Math.min(0.4, duration / 3);
      else finish();
    };
    video.onseeked = finish;
    video.src = source;
  });
}

function fileToPoster(file) {
  return new Promise((resolve, reject) => {
    const source = URL.createObjectURL(file);
    const image = new Image();
    image.onload = () => {
      const scale = Math.min(1, 900 / Math.max(image.width, image.height));
      const canvas = document.createElement("canvas");
      canvas.width = Math.max(1, Math.round(image.width * scale));
      canvas.height = Math.max(1, Math.round(image.height * scale));
      canvas.getContext("2d").drawImage(image, 0, 0, canvas.width, canvas.height);
      URL.revokeObjectURL(source);
      canvas.toBlob((blob) => {
        if (!blob) reject(new Error("Could not read that image."));
        else resolve(blob);
      }, "image/jpeg", 0.82);
    };
    image.onerror = () => {
      URL.revokeObjectURL(source);
      reject(new Error("Use a JPG, PNG, or WebP poster."));
    };
    image.src = source;
  });
}

videoInput.addEventListener("change", () => {
  const file = videoInput.files?.[0];
  videoLabel.textContent = file ? `${file.name} · ${(file.size / (1024 * 1024)).toFixed(1)} MB` : "Choose a video";
});

posterInput.addEventListener("change", () => {
  const file = posterInput.files?.[0];
  if (!file) return;
  if (posterPreview.dataset.url) URL.revokeObjectURL(posterPreview.dataset.url);
  const url = URL.createObjectURL(file);
  posterPreview.dataset.url = url;
  dropLabel.hidden = true;
  posterPreview.hidden = false;
  posterPreview.src = url;
  posterPreview.alt = "Poster preview";
});

uploadForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  uploadError.hidden = true;
  const data = new FormData(uploadForm);
  const posterFile = posterInput.files?.[0];
  const videoFile = videoInput.files?.[0];
  const title = String(data.get("title") || "").trim();
  if (!title || (!posterFile && !videoFile)) {
    showUploadError("Add a title and a video or a poster.");
    return;
  }
  if (posterFile && !posterFile.type.startsWith("image/")) {
    showUploadError("The poster needs to be an image.");
    return;
  }
  if (posterFile && posterFile.size > 12 * 1024 * 1024) {
    showUploadError("That image is larger than 12 MB.");
    return;
  }
  if (videoFile && !isVideoFile(videoFile)) {
    showUploadError("Use an MP4, WebM, or MOV video.");
    return;
  }
  if (videoFile && videoFile.size > MAX_VIDEO_BYTES) {
    showUploadError("That video is larger than 500 MB.");
    return;
  }
  uploadSubmit.disabled = true;
  uploadSubmit.textContent = "Adding…";
  try {
    let imageBlob = null;
    let duration = 0;
    if (videoFile) {
      const read = await readVideo(videoFile);
      imageBlob = read.poster;
      duration = read.duration;
    }
    if (posterFile) imageBlob = await fileToPoster(posterFile);
    const genre = String(data.get("genre") || "");
    const episodes = Number(data.get("episodes"));
    const id = `up-${crypto.randomUUID()}`;
    const record = {
      id,
      title,
      type: String(data.get("type") || "TV"),
      episodes: Number.isFinite(episodes) && episodes > 0 ? episodes : null,
      synopsis: String(data.get("synopsis") || "").trim(),
      genres: genre ? [{ name: genre }] : [],
      year: new Date().getFullYear(),
      created: Date.now(),
      imageBlob,
      hasVideo: Boolean(videoFile),
      duration,
    };
    const db = await openDb();
    const tx = db.transaction(videoFile ? ["uploads", "videos"] : ["uploads"], "readwrite");
    await new Promise((resolve, reject) => {
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
      tx.objectStore("uploads").put(record);
      if (videoFile) {
        tx.objectStore("videos").put({
          id,
          videoBlob: videoFile,
          videoType: videoFile.type || "video/mp4",
        });
      }
    });
    db.close();
    const view = rememberUpload(record);
    if (videoFile) view.videoUrl = URL.createObjectURL(videoFile);
    state.uploads = [view, ...state.uploads];
    if (videoFile) saveOrder([id, ...loadOrder().filter((entry) => entry !== id)]);
    uploadForm.reset();
    posterPreview.hidden = true;
    posterPreview.removeAttribute("src");
    dropLabel.hidden = false;
    videoLabel.textContent = "Choose a video";
    uploadDialog.close();
    state.view = videoFile ? "compiler" : "uploads";
    state.query = "";
    state.genre = null;
    searchInput.value = "";
    setActiveNav(state.view);
    render();
  } catch (error) {
    showUploadError(error.message || "Could not save that upload.");
  } finally {
    uploadSubmit.disabled = false;
    uploadSubmit.textContent = "Add to catalog";
  }
});

async function removeUpload(id) {
  const db = await openDb();
  const tx = db.transaction(["uploads", "videos"], "readwrite");
  await new Promise((resolve, reject) => {
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
    tx.objectStore("uploads").delete(id);
    tx.objectStore("videos").delete(id);
  });
  db.close();
  const removed = state.uploads.find((entry) => entry.id === id);
  if (removed?.image?.startsWith("blob:")) URL.revokeObjectURL(removed.image);
  if (removed?.videoUrl?.startsWith("blob:")) URL.revokeObjectURL(removed.videoUrl);
  state.uploads = state.uploads.filter((entry) => entry.id !== id);
  state.list = state.list.filter((entry) => entry.id !== id);
  saveOrder(loadOrder().filter((entry) => entry !== id));
  saveList();
  detail.close();
  render();
}

document.getElementById("open-upload").addEventListener("click", openUpload);
document.getElementById("close-upload").addEventListener("click", () => uploadDialog.close());
uploadDialog.addEventListener("click", (event) => {
  if (event.target === uploadDialog) uploadDialog.close();
});

document.addEventListener("keydown", (event) => {
  if (event.key === "Escape" && uploadDialog.open) uploadDialog.close();
});

saveList();
readUploads()
  .then((uploads) => { state.uploads = uploads; })
  .catch(() => { state.uploads = []; })
  .finally(() => render());
