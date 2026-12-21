// @ts-check
import { defineConfig } from 'astro/config';
import tailwindcss from '@tailwindcss/vite';

// https://astro.build/config
export default defineConfig({
  site: 'https://about.linkweave.dev',
  // Astro's default ('jsx') drops line breaks between text and inline elements,
  // so a link on its own line would be glued to the words around it.
  compressHTML: true,
  vite: {
    plugins: [tailwindcss()],
  },
});
