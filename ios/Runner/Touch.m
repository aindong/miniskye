#import "Touch.h"

@interface NSObject (MiniSkyePrivate)
- (instancetype)initForTouchAtPoint:(CGPoint)point offset:(double)offset;
- (instancetype)initForTextInput;
- (void)moveToPoint:(CGPoint)point atOffset:(double)offset;
- (void)liftUpAtOffset:(double)offset;
- (void)typeText:(NSString *)text atOffset:(double)offset typingSpeed:(NSUInteger)speed shouldRedact:(BOOL)redact;
- (instancetype)initWithName:(NSString *)name interfaceOrientation:(NSInteger)orientation;
- (void)addPointerEventPath:(id)path;
- (BOOL)synthesizeWithError:(NSError **)error;
- (id)accessibilityInterface;
- (NSArray *)activeApplications;
- (int)processIdentifier;
- (id)applicationMonitor;
- (id)monitoredApplicationWithProcessIdentifier:(int)pid;
- (NSString *)bundleID;
@end

@implementation Touch

+ (NSError *)send:(id)path {
    id event = [[NSClassFromString(@"XCSynthesizedEventRecord") alloc] initWithName:@"MiniSkye" interfaceOrientation:UIInterfaceOrientationPortrait];
    [event addPointerEventPath:path];
    NSError *error;
    if ([event synthesizeWithError:&error]) return nil;
    return error ?: [NSError errorWithDomain:@"MiniSkye" code:1 userInfo:@{NSLocalizedDescriptionKey: @"iOS refused that input"}];
}

+ (NSError *)from:(CGPoint)start to:(CGPoint)end hold:(double)hold move:(double)move {
    id path = [[NSClassFromString(@"XCPointerEventPath") alloc] initForTouchAtPoint:start offset:0];
    if (!CGPointEqualToPoint(start, end)) [path moveToPoint:end atOffset:hold + move];
    [path liftUpAtOffset:hold + move];
    return [self send:path];
}

+ (NSError *)type:(NSString *)text {
    id path = [[NSClassFromString(@"XCPointerEventPath") alloc] initForTextInput];
    [path typeText:text atOffset:0 typingSpeed:60 shouldRedact:NO];
    return [self send:path];
}

+ (NSString *)frontApp {
    XCUIDevice *device = XCUIDevice.sharedDevice;
    for (id app in [[(id)device accessibilityInterface] activeApplications]) {
        NSString *bundle = [[[(id)device applicationMonitor] monitoredApplicationWithProcessIdentifier:[app processIdentifier]] bundleID];
        if (bundle && ![bundle isEqualToString:@"com.apple.springboard"]) return bundle;
    }
    return @"com.apple.springboard";
}

@end
