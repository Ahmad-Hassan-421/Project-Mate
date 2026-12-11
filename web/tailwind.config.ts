import type { Config } from "tailwindcss";

export default {
  content: ["./src/**/*.{js,ts,jsx,tsx,mdx}"],
  theme: {
    extend: {
      colors: {
        obsidian: "#07090f",
        panel: "#0e1420",
        surface: "#141d2e",
        border: "#22304a",
        accent: "#38bdf8",
        mint: "#34d399",
        amber: "#fbbf24",
        danger: "#f87171",
      },
    },
  },
  plugins: [],
} satisfies Config;
