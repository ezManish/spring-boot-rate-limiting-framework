import { defineConfig } from 'astro/config';
import starlight from '@astrojs/starlight';

export default defineConfig({
  site: 'https://ezmanish.github.io',
  base: '/spring-boot-rate-limiting-framework',
  integrations: [
    starlight({
      title: 'TrafficControl',
      description:
        'Declarative distributed rate limiting and concurrency control for Java 21+ and Spring Boot 3.5 (Servlet MVC).',
      logo: {
        light: './src/assets/logo-light.svg',
        dark: './src/assets/logo-dark.svg',
        replacesTitle: false,
      },
      social: [
        {
          icon: 'github',
          label: 'GitHub',
          href: 'https://github.com/ezManish/spring-boot-rate-limiting-framework',
        },
      ],
      editLink: {
        baseUrl:
          'https://github.com/ezManish/spring-boot-rate-limiting-framework/edit/main/website/',
      },
      customCss: ['./src/styles/custom.css'],
      components: {
        Hero: './src/components/Hero.astro',
        Footer: './src/components/Footer.astro',
      },
      sidebar: [
        {
          label: 'Getting Started',
          items: [
            { label: 'Overview', slug: 'getting-started/overview' },
            { label: '5-Minute Quickstart', slug: 'getting-started/quickstart' },
            { label: 'Architecture & Modules', slug: 'getting-started/modules' },
          ],
        },
        {
          label: 'Core Reference',
          items: [
            { label: 'Policies & Annotations', slug: 'reference/policies' },
            { label: 'Algorithms & Multi-Rule Atomicity', slug: 'reference/algorithms' },
            { label: 'Identity, Proxies, SpEL & Plans', slug: 'reference/identity-and-plans' },
            { label: 'Concurrency & Adaptive Limiting', slug: 'reference/concurrency-and-adaptive' },
            { label: 'Configuration Properties', slug: 'reference/configuration' },
          ],
        },
        {
          label: 'HTTP, Admin & Operations',
          items: [
            { label: 'HTTP Headers & Problem Details', slug: 'operations/http-contract' },
            { label: 'Redis, Cluster & Resilience', slug: 'operations/redis-and-cluster' },
            { label: 'Deployment & Recovery', slug: 'operations/deployment' },
            { label: 'Live Admin API & Sync', slug: 'operations/admin-api' },
            { label: 'Observability & Metrics', slug: 'operations/observability' },
            {
              label: 'Validation Codes & Troubleshooting',
              slug: 'operations/validation-and-troubleshooting',
            },
          ],
        },
        {
          label: 'Guides & Release',
          items: [
            { label: 'Standalone Java Core', slug: 'guides/standalone-java' },
            { label: 'Benchmarks & Verification', slug: 'guides/benchmarks' },
            { label: 'Distributed Test Results', slug: 'guides/verification' },
            { label: 'Release Notes', slug: 'guides/release-notes' },
          ],
        },
        {
          label: 'Project',
          items: [
            { label: 'Creators & Maintainers', slug: 'project/creators' },
          ],
        },
        {
          label: 'Policies & Legal',
          collapsed: true,
          items: [
            { label: 'Privacy Policy', slug: 'legal/privacy' },
            { label: 'Security Policy', slug: 'legal/security' },
            { label: 'Terms of Use', slug: 'legal/terms' },
            { label: 'License (Apache-2.0)', slug: 'legal/license' },
            { label: 'Contributing Guide', slug: 'legal/contributing' },
          ],
        },
      ],
    }),
  ],
});
