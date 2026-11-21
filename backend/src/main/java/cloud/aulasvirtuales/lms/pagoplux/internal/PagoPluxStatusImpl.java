package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import org.springframework.stereotype.Component;

@Component
class PagoPluxStatusImpl implements PagoPluxStatus {
    private final PagoPluxConfigProvider provider;
    private final PagoPluxProperties props;

    PagoPluxStatusImpl(PagoPluxConfigProvider provider, PagoPluxProperties props) {
        this.provider = provider;
        this.props = props;
    }

    @Override
    public boolean enabled() {
        return enabled(provider.current());
    }

    @Override
    public boolean taxIncluded() {
        PagoPluxConfig c = provider.current();
        return enabled(c) && "BASE12".equals(c.taxMode());
    }

    private boolean enabled(PagoPluxConfig c) { return c.enabled() && c.ready() && props.hasPepper(); }
}
