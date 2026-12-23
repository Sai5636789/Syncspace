/**
 * Jest for pure TypeScript utilities only (`*.jest.ts`).
 * Angular component/service specs stay on Vitest (`npm test`, the Angular
 * 22 default) — Jest never sees `*.spec.ts`, Vitest never sees `*.jest.ts`.
 * @type {import('jest').Config}
 */
module.exports = {
  preset: 'ts-jest',
  testEnvironment: 'node',
  roots: ['<rootDir>/src'],
  testMatch: ['**/*.jest.ts'],
  transform: {
    '^.+\\.ts$': ['ts-jest', { tsconfig: '<rootDir>/tsconfig.jest.json' }],
  },
};
