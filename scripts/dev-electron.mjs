#!/usr/bin/env node
import cp from 'node:child_process'
import fs from 'node:fs'
import { createRequire } from 'node:module'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const __dirname = path.dirname(fileURLToPath(import.meta.url))
const outputPath = path.resolve(__dirname, '..', 'static')

if (!fs.existsSync(path.join(outputPath, 'node_modules'))) {
  cp.execSync('pnpm install', {
    cwd: outputPath,
    stdio: 'inherit'
  })
}

const requireFromStatic = createRequire(path.join(outputPath, 'package.json'))
const electronBinary = requireFromStatic('electron')

const child = cp.spawn(electronBinary, ['.', ...process.argv.slice(2)], {
  cwd: outputPath,
  stdio: 'inherit'
})

for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => {
    if (!child.killed) {
      child.kill(signal)
    }
  })
}

child.on('exit', (code, signal) => {
  if (signal) {
    process.kill(process.pid, signal)
  } else {
    process.exit(code ?? 0)
  }
})
