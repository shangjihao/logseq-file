/**
 * Unit tests for sticky-note URL construction and deduplication keys in
 * src/electron/electron/utils.js.
 */
import { describe, test } from 'node:test'
import assert from 'node:assert/strict'

import {
  buildMainWindowUrl,
  buildStickyNoteUrl,
  stickyNoteKey
} from '../../src/electron/electron/utils.js'

describe('buildStickyNoteUrl', () => {
  test('encodes sticky-note flag, repo, and special-character page name cleanly', () => {
    const base = 'lsp://logseq.com/electron.html'
    const repo = 'logseq_local_/Users/me/My Graph'
    const page = 'Project/A & B? #1 100% 笔记'
    const urlStr = buildStickyNoteUrl(base, repo, page)
    const parsed = new URL(urlStr)

    assert.equal(parsed.protocol, 'lsp:')
    assert.equal(parsed.host, 'logseq.com')
    assert.equal(parsed.pathname, '/electron.html')
    assert.equal(parsed.searchParams.get('sticky-note'), '1')
    assert.equal(parsed.searchParams.get('repo'), repo)
    assert.equal(parsed.searchParams.get('page'), page)
  })

  test('omits repo param when repo is empty or null', () => {
    const parsed = new URL(buildStickyNoteUrl('lsp://logseq.com/index.html', null, 'Daily'))
    assert.equal(parsed.searchParams.get('sticky-note'), '1')
    assert.equal(parsed.searchParams.get('repo'), null)
    assert.equal(parsed.searchParams.get('page'), 'Daily')
  })

  test('sets standby=1 when pageName is null or empty for pre-warmed pool windows', () => {
    const repo = 'logseq_local_/Users/me/Graph'
    const parsed = new URL(buildStickyNoteUrl('lsp://logseq.com/electron.html', repo, null))
    assert.equal(parsed.searchParams.get('sticky-note'), '1')
    assert.equal(parsed.searchParams.get('standby'), '1')
    assert.equal(parsed.searchParams.get('repo'), repo)
    assert.equal(parsed.searchParams.get('page'), null)
  })
})

describe('buildMainWindowUrl', () => {
  test('attaches repo query param when provided without sticky-note flag', () => {
    const repo = 'logseq_local_/Users/me/Graph B'
    const parsed = new URL(buildMainWindowUrl('lsp://logseq.com/electron.html', repo))
    assert.equal(parsed.searchParams.get('repo'), repo)
    assert.equal(parsed.searchParams.get('sticky-note'), null)
  })
})

describe('stickyNoteKey', () => {
  test('normalizes page names case-insensitively and trims whitespace', () => {
    assert.equal(
      stickyNoteKey('/Users/a/graph', 'My Page'),
      stickyNoteKey('/Users/a/graph', '  my page  ')
    )
  })

  test('strips boundary slashes and normalizes Unicode NFC/NFD', () => {
    assert.equal(
      stickyNoteKey('/Users/a/graph', '/Foo/'),
      stickyNoteKey('/Users/a/graph', 'foo')
    )
    assert.equal(
      stickyNoteKey('/Users/a/Cafe\u0301', 'Note\u0301'),
      stickyNoteKey('/Users/a/Caf\u00e9', 'Not\u00e9')
    )
  })

  test('distinguishes different graphs and different pages', () => {
    assert.notEqual(
      stickyNoteKey('/Users/a/graph1', 'My Page'),
      stickyNoteKey('/Users/a/graph2', 'My Page')
    )
    assert.notEqual(
      stickyNoteKey('/Users/a/graph1', 'Page A'),
      stickyNoteKey('/Users/a/graph1', 'Page B')
    )
  })
})
