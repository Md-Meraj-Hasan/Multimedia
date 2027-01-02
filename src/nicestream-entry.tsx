import React from 'react';
import { createRoot } from 'react-dom/client';
import NiceStreamApp from './nicestream/NiceStreamApp';
import './nicestream.css';

const root = document.getElementById('nicestream-root');
if (!root) throw new Error('NiceStream mount point is missing.');
createRoot(root).render(
  <React.StrictMode>
    <NiceStreamApp />
  </React.StrictMode>
);
