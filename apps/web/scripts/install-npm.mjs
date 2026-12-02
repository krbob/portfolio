import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { mkdtempSync, readFileSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { URL } from 'node:url'

const { packageManager } = JSON.parse(readFileSync(new URL('../package.json', import.meta.url), 'utf8'))
const pin = /^npm@(\d+\.\d+\.\d+)(?:\+([a-z0-9-]+)\.([a-f0-9]+))?$/.exec(packageManager ?? '')
if (!pin) throw new Error('packageManager must pin an exact npm version, optionally with a digest')
const [, version, algorithm, expectedDigest] = pin
const spec = `npm@${version}`
function install(target) {
  const args = ['install', '--global', '--ignore-scripts', '--no-audit', '--no-fund', target]
  execFileSync('npm', args, { stdio: 'inherit' })
}

if (expectedDigest) {
  const directory = mkdtempSync(join(tmpdir(), 'portfolio-npm-'))
  try {
    const filename = execFileSync('npm', ['pack', spec, '--ignore-scripts', '--silent'], {
      cwd: directory,
      encoding: 'utf8',
    }).trim()
    const archive = join(directory, filename)
    const actualDigest = createHash(algorithm).update(readFileSync(archive)).digest('hex')
    if (actualDigest !== expectedDigest) throw new Error(`Digest mismatch for ${spec}`)
    install(archive)
  } finally {
    rmSync(directory, { recursive: true, force: true })
  }
} else {
  install(spec)
}

const actual = execFileSync('npm', ['--version'], { encoding: 'utf8' }).trim()
if (actual !== version) throw new Error(`Expected ${spec}, found npm@${actual}`)
