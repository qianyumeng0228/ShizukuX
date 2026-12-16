// axeron.js — helper module served by ShizukuX at ax://axeron.js/
// Mirrors AxManager's helper: promise-based exec on top of the callback bridge.
let callbackCounter = 0;

export function exec(command, options) {
  if (typeof options === "undefined") {
    options = {};
  }
  return new Promise((resolve, reject) => {
    const name = `axeron_exec_callback_${Date.now()}_${callbackCounter++}`;
    window[name] = (errno, stdout, stderr) => {
      delete window[name];
      resolve({ errno, stdout, stderr });
    };
    try {
      Axeron.exec(command, JSON.stringify(options), name);
    } catch (error) {
      delete window[name];
      reject(error);
    }
  });
}

export const moduleInfo = () => JSON.parse(Axeron.moduleInfo());
export const toast = (msg) => Axeron.toast(msg);
export default { exec, moduleInfo, toast };