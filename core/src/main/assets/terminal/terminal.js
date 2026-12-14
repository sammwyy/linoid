'use strict';

window.addEventListener('message', event => {
    const channel = event.ports[0];
    const config = JSON.parse(event.data);
    const terminal = new Terminal({
        fontFamily: 'monospace', fontSize: config.font, lineHeight: 1.12,
        cursorBlink: true, scrollback: config.lines, allowProposedApi: false,
        theme: {
            background: '#0f1c29', foreground: '#e4edf3', cursor: '#95f1cf',
            green: '#8bdfb3', brightGreen: '#95f1cf', blue: '#72b4ff',
            red: '#ff8279', yellow: '#ffda8b', selectionBackground: '#31516b'
        }
    });
    const fit = new FitAddon.FitAddon();
    terminal.loadAddon(fit);
    const container = document.getElementById('terminal');
    terminal.open(container);
    terminal.textarea.autocapitalize = 'off';
    terminal.textarea.autocomplete = 'off';
    terminal.textarea.spellcheck = false;
    terminal.textarea.setAttribute('autocorrect', 'off');
    let live = false;
    terminal.onData(data => { if (live) channel.postMessage('I' + data); });
    const resize = () => channel.postMessage(`W${terminal.rows} ${terminal.cols}`);
    terminal.onResize(resize);
    new ResizeObserver(() => fit.fit()).observe(container);
    channel.onmessage = ({ data }) => {
        if (data[0] === 'O') terminal.write(data.slice(1));
        if (data[0] === 'F') terminal.focus();
        if (data[0] === 'R') {
            live = false;
            terminal.reset();
            terminal.write(data.slice(1), () => {
                live = true;
                resize();
                terminal.focus();
            });
        }
    };
    fit.fit();
    channel.postMessage('ready');
}, { once: true });
