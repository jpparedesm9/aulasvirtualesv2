package cloud.aulasvirtuales.lms.shared.error;

public class DomainException extends RuntimeException {
    private final ErrorCode code;
    private final transient Object[] args;

    public DomainException(ErrorCode code, Object... args) {
        super(code.name());
        this.code = code;
        this.args = args;
    }

    public ErrorCode code() { return code; }
    public Object[] args() { return args; }
}
