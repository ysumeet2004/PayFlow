# PayFlow frontend

- `index.html` and `public/landing.css`: the landing page, plain HTML served at `/`.
- `public/assets`: third-party design library files used by the landing page (tasteskill 2.5.1). Do not edit them.
- `app.html` and `src`: the React app, served at `/app`, `/login`, `/register` and `/invite`.

```bash
npm install
npm run dev
npm run build
npm run lint
```

Browser checks, with both servers running and the demo accounts in `../.env`:

```bash
node scripts/crawl.mjs <output folder> 1440
node scripts/flow.mjs <output folder>
```

Running the backend and hosting rules: `../docs/OPERATIONS.md`.
