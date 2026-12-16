import {
  BrowserRouter,
  Navigate,
  Route,
  Routes,
} from 'react-router-dom';

import PortalLayout from '../layouts/PortalLayout';
import PortalPage from '../components/common/PortalPage';
import NotFoundPage from '../pages/NotFoundPage';
import { portals } from '../config/portals';

export default function AppRouter() {
  return (
    <BrowserRouter>
      <Routes>
        <Route path="/" element={<PortalLayout />}>
          <Route
            index
            element={<Navigate to="/farmer" replace />}
          />

          {portals.map((portal) => (
            <Route
              key={portal.path}
              path={portal.path}
              element={
                <PortalPage
                  title={`Cổng ${portal.name}`}
                  description={portal.description}
                  portalPath={portal.path}
                />
              }
            />
          ))}

          <Route path="*" element={<NotFoundPage />} />
        </Route>
      </Routes>
    </BrowserRouter>
  );
}