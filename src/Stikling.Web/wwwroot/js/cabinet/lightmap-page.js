// Starts the light map on the plain page the site serves at /light-map. Someone who uses Stikling gets the app on the
// same address, and the app starts the map itself.

import { mount } from "./lightmap-view.js";

const root = document.querySelector(".light-map");
if (root && !document.documentElement.classList.contains("returning"))
    mount(root);
