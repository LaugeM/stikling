// Starts the plant cabinet planner on the plain page the site serves at /cabinet. Someone who uses Stikling gets the app
// on the same address, and the app starts the planner itself.

import { mount } from "./cabinet-view.js";

const root = document.querySelector(".cabinet-planner");
if (root && !document.documentElement.classList.contains("returning"))
    mount(root);
