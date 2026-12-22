import js from '@eslint/js';
import tseslint from 'typescript-eslint';

export default tseslint.config(
  { ignores: ['dist', 'node_modules', 'drizzle', 'web/static/vendor'] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    // The website's plain browser scripts. Leaflet (`L`) is loaded by dispatcher.html.
    files: ['web/**/*.js'],
    languageOptions: {
      globals: Object.fromEntries(
        [
          'window', 'document', 'location', 'navigator', 'console', 'fetch',
          'setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'L',
        ].map((name) => [name, 'readonly']),
      ),
    },
    // Some scripts also list their globals in a `/* global */` comment; that is not a redeclaration.
    rules: { 'no-redeclare': ['error', { builtinGlobals: false }] },
  },
);
