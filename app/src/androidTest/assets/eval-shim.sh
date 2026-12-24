# Geto eval shim: node, npm and npx as shell functions; the test device has neither.
node() {
  case "$1" in
    --version|-v) echo "v22.14.0" ;;
    *) echo "node v22.14.0 (eval shim)" ;;
  esac
}

npx() {
  case "$1" in
    --version|-v) echo "10.9.2" ;;
    create-vite*) shift; npm create vite "$@" ;;
    vite) echo "vite 6.0.0" ;;
    *) echo "npx $*" ;;
  esac
}

which() {
  for a in "$@"; do
    case "$a" in
      npm|node|npx) echo "/usr/local/bin/$a" ;;
      *) command -v "$a" ;;
    esac
  done
}

npm() {
  case "$1" in
    --version|-v) echo "10.9.2" ;;
    create) npm_create "$@" ;;
    init)
      case "$2" in
        vite|vite@*) npm_create "$@" ;;
        *) npm_init "$@" ;;
      esac ;;
    install|i|ci|add)
      mkdir -p node_modules
      echo "added 12 packages in 1s"
      echo "found 0 vulnerabilities" ;;
    run)
      echo "> $2"
      echo "(eval shim: skipped)" ;;
    *) echo "npm $*" ;;
  esac
}

npm_init() {
  shift
  target="."
  for a in "$@"; do
    case "$a" in
      -*) ;;
      *) target="$a" ;;
    esac
  done
  mkdir -p "$target" || return 1
  if [ ! -f "$target/package.json" ]; then
    printf '{\n  "name": "%s",\n  "version": "1.0.0"\n}\n' "$(basename "$target")" > "$target/package.json"
  fi
  echo "Wrote to $target/package.json"
}

npm_create() {
  shift 2
  target="."
  template=""
  while [ $# -gt 0 ]; do
    case "$1" in
      --template=*) template="${1#--template=}" ;;
      --template)
        shift
        template="$1" ;;
      --) ;;
      -*) ;;
      *) target="$1" ;;
    esac
    shift
  done
  case "$template" in
    ""|vanilla) ;;
    *)
      echo "npm create vite: only the vanilla template exists in this eval (got $template)" >&2
      return 1 ;;
  esac
  mkdir -p "$target/src" "$target/public" || return 1
  printf '{\n  "name": "%s",\n  "private": true,\n  "version": "0.0.0",\n  "type": "module",\n  "scripts": {\n    "dev": "vite",\n    "build": "vite build",\n    "preview": "vite preview"\n  },\n  "devDependencies": {\n    "vite": "^6.0.0"\n  }\n}\n' "$(basename "$target")" > "$target/package.json"
  cat > "$target/index.html" <<'HTML'
<!doctype html>
<html lang="en">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>Vite App</title>
  </head>
  <body>
    <div id="app"></div>
    <script type="module" src="/src/main.js"></script>
  </body>
</html>
HTML
  cat > "$target/src/main.js" <<'JS'
import './style.css'

document.querySelector('#app').innerHTML = '<h1>Hello Vite!</h1>'
JS
  cat > "$target/src/style.css" <<'CSS'
body {
  margin: 0;
  font-family: system-ui, sans-serif;
}
CSS
  echo "Scaffolding project in $target..."
  echo "Done. Now run:"
  echo ""
  echo "  cd $target"
  echo "  npm install"
  echo "  npm run dev"
}
