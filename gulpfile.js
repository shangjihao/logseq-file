const fs = require('fs')
const cp = require('child_process')
const path = require('path')
const { Transform } = require('stream')
const gulp = require('gulp')
const del = require('del')
const ip = require('ip')

const outputPath = path.join(__dirname, 'static')
const resourcesPath = path.join(__dirname, 'resources')
const publicStaticPath = path.join(__dirname, 'public/static')
const resourceFilePath = path.join(resourcesPath, '**')
const outputFilePath = path.join(outputPath, '**')

function skipUnchanged (destDir) {
  return new Transform({
    objectMode: true,
    transform (file, _enc, cb) {
      const destFile = path.join(destDir, file.relative)
      try {
        const destStat = fs.statSync(destFile)
        if (file.isDirectory()) {
          return cb()
        }
        if (file.stat && destStat.mtimeMs >= file.stat.mtimeMs && destStat.size === file.stat.size) {
          return cb()
        }
      } catch (_) {
        // Destination path does not exist yet
      }
      cb(null, file)
    }
  })
}

const css = {
  watchCSS () {
    return cp.spawn(`pnpm css:watch`, {
      shell: true,
      stdio: 'inherit'
    })
  },

  buildCSS () {
    return cp.spawn(`pnpm css:build`, {
      shell: true,
      stdio: 'inherit'
    })
  }
}

const common = {
  clean () {
    return del(['./static/**/*', '!./static/pnpm-lock.yaml', '!./static/pnpm-workspace.yaml', '!./static/node_modules'])
  },

  syncResourceFile () {
    return gulp.src(resourceFilePath)
      .pipe(skipUnchanged(outputPath))
      .pipe(gulp.dest(outputPath))
  },

  // NOTE: All assets from node_modules are copied to the output directory
  syncAssetFiles (...params) {
    const jsDest = path.join(outputPath, 'js')
    const pdfjsDest = path.join(outputPath, 'js', 'pdfjs')
    const pdfjsCmapsDest = path.join(outputPath, 'js', 'pdfjs', 'cmaps')
    const cssDest = path.join(outputPath, 'css')
    const interDest = path.join(outputPath, 'css', 'Inter (web)')
    const fontsDest = path.join(outputPath, 'css', 'fonts')

    return gulp.parallel(
      () => gulp.src([
        'node_modules/katex/dist/katex.min.js',
        'node_modules/katex/dist/contrib/mhchem.min.js',
        'node_modules/html2canvas/dist/html2canvas.min.js',
        'node_modules/interactjs/dist/interact.min.js',
        'node_modules/photoswipe/dist/umd/*.js',
        'node_modules/reveal.js/dist/reveal.js',
        'node_modules/shepherd.js/dist/js/shepherd.min.js',
        'node_modules/marked/lib/marked.umd.js',
        'node_modules/@highlightjs/cdn-assets/highlight.min.js',
        'node_modules/@isomorphic-git/lightning-fs/dist/lightning-fs.min.js',
        'packages/amplify/dist/amplify.js'
      ]).pipe(skipUnchanged(jsDest)).pipe(gulp.dest(jsDest)),
      () => gulp.src([
        'node_modules/pdfjs-dist/legacy/build/pdf.mjs',
        'node_modules/pdfjs-dist/legacy/build/pdf.worker.mjs',
        'node_modules/pdfjs-dist/legacy/web/pdf_viewer.mjs',
      ]).pipe(skipUnchanged(pdfjsDest)).pipe(gulp.dest(pdfjsDest)),
      () => gulp.src([
        'node_modules/pdfjs-dist/cmaps/*.*',
      ]).pipe(skipUnchanged(pdfjsCmapsDest)).pipe(gulp.dest(pdfjsCmapsDest)),
      () => gulp.src([
        'node_modules/@tabler/icons/iconfont/tabler-icons.min.css',
        'node_modules/inter-ui/inter.css',
        'node_modules/reveal.js/dist/theme/fonts/source-sans-pro/**',
      ]).pipe(skipUnchanged(cssDest)).pipe(gulp.dest(cssDest)),
      () => gulp.src('node_modules/inter-ui/Inter (web)/*.*')
        .pipe(skipUnchanged(interDest)).pipe(gulp.dest(interDest)),
      () => gulp.src([
        'node_modules/@tabler/icons/iconfont/fonts/**',
        'node_modules/katex/dist/fonts/*.woff2'
      ]).pipe(skipUnchanged(fontsDest)).pipe(gulp.dest(fontsDest)),
    )(...params)
  },

  keepSyncResourceFile () {
    return gulp.watch(resourceFilePath, { ignoreInitial: true }, common.syncResourceFile)
  },

  syncAllStatic () {
    return gulp.src([
      outputFilePath,
      '!' + path.join(outputPath, 'node_modules/**')
    ]).pipe(skipUnchanged(publicStaticPath)).pipe(gulp.dest(publicStaticPath))
  },

  syncJS_CSSinRt () {
    return gulp.src([
      path.join(outputPath, 'js/**'),
      path.join(outputPath, 'css/**')
    ], { base: outputPath }).pipe(skipUnchanged(publicStaticPath)).pipe(gulp.dest(publicStaticPath))
  },

  keepSyncStaticInRt () {
    return gulp.watch([
      path.join(outputPath, 'js/**'),
      path.join(outputPath, 'css/**')
    ], { ignoreInitial: true }, common.syncJS_CSSinRt)
  },

  async runCapWithLocalDevServerEntry (cb) {
    const mode = process.env.PLATFORM || 'ios'

    const IP = ip.address()
    const LOGSEQ_APP_SERVER_URL = `http://${IP}:3001`

    if (typeof global.fetch === 'function') {
      try {
        await fetch(LOGSEQ_APP_SERVER_URL)
      } catch (e) {
        return cb(new Error(`/* ❌ Please check if the service is ON. (${LOGSEQ_APP_SERVER_URL}) ❌ */`))
      }
    }

    console.log(`------ Cap ${mode.toUpperCase()} -----`)
    console.log(`Dev serve at: ${LOGSEQ_APP_SERVER_URL}`)
    console.log(`--------------------------------------`)

    cp.execSync(`npx cap sync ${mode}`, {
      stdio: 'inherit',
      env: Object.assign(process.env, {
        LOGSEQ_APP_SERVER_URL
      })
    })

    cp.execSync(`rm -rf ios/App/App/public/static/out`, {
      stdio: 'inherit'
    })


    cp.execSync(`npx cap run ${mode} --external`, {
      stdio: 'inherit',
      env: Object.assign(process.env, {
        LOGSEQ_APP_SERVER_URL
      })
    })

    cb()
  }
}

exports.electron = async () => {
  cp.execSync('node scripts/dev-electron.mjs', {
    cwd: __dirname,
    stdio: 'inherit'
  })
}

exports.electronMaker = async () => {
  cp.execSync('pnpm cljs:release-electron', {
    stdio: 'inherit'
  })

  const pkgPath = path.join(outputPath, 'package.json')
  const pkg = require(pkgPath)
  const version = fs.readFileSync(path.join(__dirname, 'src/main/frontend/version.cljs'))
    .toString().match(/[0-9.]{3,}/)[0]

  if (!version) {
    throw new Error('release version error in src/**/*/version.cljs')
  }

  pkg.version = version
  fs.writeFileSync(pkgPath, JSON.stringify(pkg, null, 2))

  if (!fs.existsSync(path.join(outputPath, 'node_modules'))) {
    cp.execSync('pnpm install', {
      cwd: outputPath,
      stdio: 'inherit'
    })
  }

  cp.execSync('pnpm electron:make', {
    cwd: outputPath,
    stdio: 'inherit'
  })
}

exports.cap = gulp.series(common.syncAllStatic, common.runCapWithLocalDevServerEntry)
exports.clean = common.clean
exports.watch = gulp.series(
  gulp.parallel(common.syncResourceFile, common.syncAssetFiles),
  gulp.parallel(common.keepSyncResourceFile, css.watchCSS)
)
exports.watchMobile = gulp.series(
  gulp.parallel(common.syncResourceFile, common.syncAssetFiles),
  common.syncAllStatic,
  gulp.parallel(common.keepSyncResourceFile, css.watchCSS)
)
exports.build = gulp.series(
  common.clean,
  gulp.parallel(common.syncResourceFile, common.syncAssetFiles, css.buildCSS)
)
