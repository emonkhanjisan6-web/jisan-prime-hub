// JisAn Prime Hub — Developed by Jisan Khan
// Generates PNG icons from icon.svg (run in CI after: npm install --no-save sharp)
import sharp from "sharp";
import { mkdirSync } from "node:fs";

mkdirSync("build", { recursive: true });
await sharp("icon.svg").resize(192, 192).png().toFile("icon-192.png");
await sharp("icon.svg").resize(512, 512).png().toFile("icon-512.png");
await sharp("icon.svg").resize(512, 512).png().toFile("build/icon.png");
console.log("Icons generated: icon-192.png, icon-512.png, build/icon.png");
