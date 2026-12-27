import { defineConfig } from 'vitepress'
import llmstxtPlugin from 'vitepress-plugin-llmstxt'

import { codeParts } from './code-parts'
import { atscriptGrammar } from './grammar'

const TITLE = 'Atscript for Java'
const DESCRIPTION =
  'Java records, validation, database tables and REST endpoints for Spring Boot, from the Atscript models your UI uses'

const sidebar = [
  {
    text: 'Getting Started',
    items: [
      { text: 'What is Atscript for Java', link: '/guide/' },
      { text: 'Why Atscript for Java', link: '/guide/why' },
      { text: 'Quick Start', link: '/guide/quick-start' },
      { text: 'Core Concepts', link: '/guide/concepts' },
      { text: 'The Demo Application', link: '/guide/demo' },
      { text: 'Node and npm for Java Developers', link: '/guide/node' },
      { text: 'Setup', link: '/guide/setup' },
    ],
  },
  {
    text: 'Models',
    items: [
      { text: 'Records and Validation', link: '/models/' },
      { text: 'JSON Schema and OpenAPI', link: '/models/openapi' },
    ],
  },
  {
    text: 'Tables',
    items: [
      { text: 'Overview', link: '/tables/' },
      { text: 'Table Controllers', link: '/tables/controllers' },
      { text: 'Requests and Answers', link: '/tables/requests' },
      { text: 'Tiles, Charts and Totals', link: '/tables/totals' },
      { text: 'Actions', link: '/tables/actions' },
      { text: 'Saved Table Presets', link: '/tables/presets' },
      { text: 'Tables in Your Own Code', link: '/tables/rows' },
      { text: 'Rows of Many Customers', link: '/tables/owners' },
      { text: 'Rows Without a Network', link: '/tables/offline' },
      { text: 'Databases', link: '/tables/databases' },
    ],
  },
  {
    text: 'Workflows',
    items: [
      { text: 'Overview', link: '/workflows/' },
      { text: 'Forms and Actions', link: '/workflows/forms' },
      { text: 'States and Links', link: '/workflows/states' },
      { text: 'Example: An Approval by Email', link: '/workflows/example' },
    ],
  },
  {
    text: 'Users and Sign-In',
    items: [
      { text: 'Overview', link: '/users/' },
      { text: 'Signing In', link: '/users/sign-in' },
      { text: 'Passkeys', link: '/users/passkeys' },
      { text: 'Recovery Codes', link: '/users/recovery-codes' },
      { text: 'Recovery, Sign-Up, Invitations', link: '/users/accounts' },
      { text: 'Manage Users in Your Code', link: '/users/manage' },
      { text: 'Before Going Live', link: '/users/production' },
    ],
  },
  {
    text: 'Access Control (ARBAC)',
    items: [
      { text: 'Roles', link: '/access/' },
      { text: 'Roles by Example', link: '/access/examples' },
      { text: 'Protect Your Own Endpoints', link: '/access/endpoints' },
      { text: 'Roles and Scopes in Detail', link: '/access/roles' },
      { text: 'Rules Written by Hand', link: '/access/rules' },
      { text: 'Sign-In with an aooth Server', link: '/access/sign-in' },
    ],
  },
  {
    text: 'AI Assistants',
    items: [{ text: 'Tools (MCP)', link: '/assistants/' }],
  },
  {
    text: 'Reference',
    items: [{ text: 'Settings', link: '/reference/settings' }],
  },
  {
    text: 'Resources',
    items: [
      { text: 'Skill for AI Agents', link: 'https://github.com/moostjs/atscript-java/tree/main/skills/atscript-java' },
      { text: 'All Pages as One Text', link: 'https://java.atscript.dev/llms-full.txt' },
      { text: 'Releases', link: 'https://github.com/moostjs/atscript-java/releases' },
    ],
  },
]

export default defineConfig({
  sitemap: { hostname: 'https://java.atscript.dev' },
  // One address per page for search engines: the same as in the sitemap.
  transformHead: ({ pageData }) => {
    if (pageData.isNotFound) return []
    const path = pageData.relativePath.replace(/(^|\/)index\.md$/, '$1').replace(/\.md$/, '')
    return [['link', { rel: 'canonical', href: `https://java.atscript.dev/${path}` }]]
  },
  title: TITLE,
  description: DESCRIPTION,
  lang: 'en-US',
  lastUpdated: true,
  cleanUrls: true,
  vite: { plugins: [llmstxtPlugin({ hostname: 'https://java.atscript.dev' })] },
  head: [
    ['link', { rel: 'icon', href: '/logo.svg' }],
    ['meta', { name: 'theme-color', content: '#471AEC' }],
    ['meta', { property: 'og:type', content: 'website' }],
    ['meta', { property: 'og:title', content: TITLE }],
    ['meta', { property: 'og:description', content: DESCRIPTION }],
    ['script', { async: '', src: 'https://scripts.simpleanalyticscdn.com/latest.js' }],
  ],
  markdown: {
    theme: { light: 'github-light', dark: 'github-dark' },
    codeTransformers: [codeParts],
    languages: ['java', 'kotlin', 'xml', 'typescript', 'javascript', 'vue', 'json', 'yaml', 'bash', atscriptGrammar as any],
  },
  themeConfig: {
    logo: '/logo.svg',
    siteTitle: TITLE,
    nav: [
      { text: 'Guide', link: '/guide/' },
      { text: 'Tables', link: '/tables/' },
      { text: 'Workflows', link: '/workflows/' },
      {
        text: 'Users',
        items: [
          { text: 'Sign-In', link: '/users/' },
          { text: 'Access Control (ARBAC)', link: '/access/' },
        ],
      },
      {
        text: 'Ecosystem',
        items: [
          { text: 'Demo Application', link: '/guide/demo' },
          { text: 'Atscript', link: 'https://atscript.dev' },
          { text: 'Atscript DB', link: 'https://db.atscript.dev' },
          { text: 'Atscript UI', link: 'https://ui.atscript.dev' },
        ],
      },
    ],
    sidebar,
    socialLinks: [{ icon: 'github', link: 'https://github.com/moostjs/atscript-java' }],
    search: { provider: 'local' },
    editLink: {
      pattern: 'https://github.com/moostjs/atscript-java/edit/main/docs/:path',
      text: 'Edit this page on GitHub',
    },
    footer: { message: 'Released under the MIT License.' },
  },
})
